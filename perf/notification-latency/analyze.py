#!/usr/bin/env python3
"""results 폴더의 측정 결과를 읽어 판별, 단계(stage)별, 구간별 지연 표를 출력한다. 표준 라이브러리만 쓴다.

사용: python3 analyze.py [results 폴더] (기본: 이 파일 옆의 results)

구간은 좋아요 시작 시각(첫 좋아요)을 0으로 한 이벤트 발생 시각 기준이다.
  워밍업  0 ~ warmup_seconds        표에서 뺀다
  평소    워밍업 끝 ~ 몰림 시작 전
  몰림    spike_start ~ spike_start + spike_seconds
  몰림 뒤 몰림이 끝난 뒤. 밀린 알림이 여기 들어가므로 평소와 따로 본다
DB 표는 알림마다 저장 시각 - outbox.createdAt(ms) 원자료로 계산해 정확하다.
latency.csv의 notification_created_at은 알림이 저장된 시각이다(어느 컬럼에서 읽는지는 run.sh).
단계 표는 Prometheus histogram 버킷의 증가분으로 계산한 값이라 버킷 경계 사이를 직선으로 이어 추정한다.
그 구간의 시각은 알림이 아니라 기록된 시각(스크레이프 5초 간격)이다. 최대는 DB 표에 있다.
"""
import csv
import json
import math
import sys
from datetime import datetime
from pathlib import Path

STAGES = ["picked", "saved", "pushed"]
SEGMENTS = ["평소", "몰림", "몰림 뒤"]


def percentile(sorted_values, p):
    """nearest-rank 방식. 값이 없으면 None"""
    if not sorted_values:
        return None
    rank = max(1, math.ceil(p / 100 * len(sorted_values)))
    return sorted_values[rank - 1]


def histogram_quantile(q, buckets):
    """buckets: [(상한(초), 누적 개수)] 상한 오름차순, 마지막은 inf. Prometheus와 같은 직선 보간"""
    if not buckets or buckets[-1][1] <= 0:
        return None
    target = q * buckets[-1][1]
    prev_bound, prev_count = 0.0, 0.0
    for bound, count in buckets:
        if count >= target:
            if math.isinf(bound):
                return math.inf
            if count == prev_count:
                return bound
            return prev_bound + (bound - prev_bound) * (target - prev_count) / (count - prev_count)
        prev_bound, prev_count = bound, count
    return prev_bound


def parse_time(text):
    return datetime.strptime(text, "%Y-%m-%d %H:%M:%S.%f")


def load_runs(root):
    runs = []
    for meta_path in sorted(root.glob("*/meta.json")):
        run_dir = meta_path.parent
        meta = json.loads(meta_path.read_text())
        runs.append((run_dir, meta))
    return runs


def segment_of(offset_s, meta):
    if offset_s < meta["warmup_seconds"]:
        return None
    start = meta["spike_start_seconds"]
    if offset_s < start:
        return "평소"
    if offset_s < start + meta["spike_seconds"]:
        return "몰림"
    return "몰림 뒤"


def db_delays(run_dir, meta):
    """구간 이름 -> 지연(ms) 목록. 첫 좋아요를 0초로 본다"""
    rows = list(csv.DictReader((run_dir / "latency.csv").open()))
    if not rows:
        return {}
    times = [parse_time(r["outbox_created_at"]) for r in rows]
    origin = min(times)
    out = {name: [] for name in SEGMENTS}
    for row, t in zip(rows, times):
        seg = segment_of((t - origin).total_seconds(), meta)
        if seg:
            out[seg].append(float(row["delay_ms"]))
    return out


BACKLOG_MS = 2000


def drain_stats(run_dir, meta):
    """밀린 알림(저장 지연 BACKLOG_MS 초과)이 다 빠진 시각과 그동안 저장 속도.
    (몰림 끝 기준 초, 저장 속도 건/s)를 돌려준다. 밀린 알림이 없으면 (0.0, None)"""
    rows = list(csv.DictReader((run_dir / "latency.csv").open()))
    origin = min(parse_time(r["outbox_created_at"]) for r in rows)
    saved = sorted(((parse_time(r["notification_created_at"]) - origin).total_seconds(), float(r["delay_ms"])) for r in rows)
    spike_start = meta["spike_start_seconds"]
    spike_end = spike_start + meta["spike_seconds"]
    backlog = [t for t, d in saved if d > BACKLOG_MS]
    if not backlog:
        return 0.0, None
    finish = backlog[-1]
    count = sum(1 for t, _ in saved if spike_start <= t <= finish)
    return finish - spike_end, count / (finish - spike_start)


def bucket_series(run_dir):
    """stage -> {상한: [(시각, 누적)]}"""
    data = json.loads((run_dir / "prom-buckets.json").read_text())["data"]["result"]
    series = {}
    for item in data:
        stage, le = item["metric"]["stage"], item["metric"]["le"]
        bound = math.inf if le == "+Inf" else float(le)
        series.setdefault(stage, {})[bound] = [(float(t), float(v)) for t, v in item["values"]]
    return series


def value_at(points, ts):
    """ts 이하의 마지막 스크레이프 값. 앞서 값이 없으면 0(앱이 뜨기 전)"""
    last = 0.0
    for t, v in points:
        if t > ts:
            break
        last = v
    return last


def segment_windows(meta):
    """구간 이름 -> [(시작 epoch초, 끝 epoch초)]. 워밍업 뒤부터 끝(Prometheus 마지막 시각)까지"""
    t0 = meta["t0_epoch_ms"] / 1000 + meta["like_start_seconds"]
    warm_end = t0 + meta["warmup_seconds"]
    spike_start = t0 + meta["spike_start_seconds"]
    spike_end = spike_start + meta["spike_seconds"]
    end = meta["prometheus_end_epoch_s"]
    return {
        "평소": [(warm_end, spike_start)],
        "몰림": [(spike_start, spike_end)],
        "몰림 뒤": [(spike_end, end)],
    }


def stage_stats(run_dir, meta):
    """(stage, 구간) -> {"buckets": [(상한, 증가분)], "max": 초}"""
    series = bucket_series(run_dir)
    windows = segment_windows(meta)
    result = {}
    for stage in STAGES:
        for seg in SEGMENTS:
            totals = {}
            for bound, points in series.get(stage, {}).items():
                totals[bound] = sum(value_at(points, e) - value_at(points, s) for s, e in windows[seg])
            result[(stage, seg)] = {"buckets": sorted(totals.items())}
    return result


def ms(seconds):
    if seconds is None:
        return "-"
    return "30초 초과" if math.isinf(seconds) else f"{seconds * 1000:.0f}"


def fmt_ms(value):
    return "-" if value is None else f"{value:.1f}"


def print_table(title, header, rows):
    print(f"\n{title}")
    widths = [max(len(str(x)) for x in col) for col in zip(header, *rows)]
    line = "  ".join(h.ljust(w) for h, w in zip(header, widths))
    print(line)
    print("-" * len(line))
    for row in rows:
        print("  ".join(str(c).ljust(w) for c, w in zip(row, widths)))


def push_report(run_dir, meta):
    """서버(instance)별 푸시 건수와, 서버를 합친 발행부터 소켓 전송까지의 지연. 푸시 메트릭이 없는 옛 결과는 건너뛴다.
    값은 앱을 새로 띄운 뒤의 누적(워밍업 포함)이라 위의 구간 표와 건수가 다르다"""
    path = run_dir / "prom-push.json"
    if not path.exists():
        return
    result = json.loads(path.read_text())["data"]["result"]
    last = lambda item: float(item["values"][-1][1])
    counts = {}
    buckets = {}
    for item in result:
        name, labels = item["metric"]["__name__"], item["metric"]
        if name in ("push_receive_total", "push_publish_total", "push_sessions", "push_subscribed"):
            key = (name, labels.get("result", ""), labels["instance"])
            counts[key] = last(item)
        elif name == "push_delivery_latency_seconds_bucket":
            bound = math.inf if labels["le"] == "+Inf" else float(labels["le"])
            buckets[bound] = buckets.get(bound, 0.0) + last(item)
    if not counts:
        return
    print(f"\n{meta['version']} 회차 {meta['round']}: 푸시 메트릭 (서버별, 앱 기동 뒤 누적)")
    for (name, res, instance), value in sorted(counts.items(), key=lambda kv: (kv[0][2], kv[0][0], kv[0][1])):
        print(f"  {instance} {name}{'{result=' + res + '}' if res else ''} = {value:.0f}")
    merged = sorted(buckets.items())
    if merged and merged[-1][1] > 0:
        print(f"  발행부터 소켓 전송까지(서버 합산, {int(merged[-1][1])}건): "
              f"p50 {ms(histogram_quantile(0.5, merged))}ms, p95 {ms(histogram_quantile(0.95, merged))}ms, "
              f"p99 {ms(histogram_quantile(0.99, merged))}ms")


def main():
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / "results"
    runs = load_runs(root)
    if not runs:
        sys.exit(f"결과가 없습니다: {root}")

    by_version = {}
    for run_dir, meta in runs:
        by_version.setdefault(meta["version"], []).append((run_dir, meta))

    print(f"밀린 알림 = 저장 지연이 {BACKLOG_MS}ms를 넘는 알림(평소 최대가 1.3초 안쪽이라 그 위는 몰림의 영향으로 본다).")
    print("정의: 구간은 첫 좋아요를 0초로 한 이벤트 발생 시각 기준(평소/몰림/몰림 뒤). 밀린 알림이 다 빠진 시각 = 밀린 알림 중 마지막")
    print("      알림 저장 시각 - (첫 좋아요 + 몰림 끝), 저장 속도 = 몰림 시작부터 그 시각까지 저장된 알림 수 / 걸린 초.")
    print("      Prometheus 표는 스크레이프 5초 간격 근사다. 분위수가 가장 큰 버킷(30초)을 넘으면 '30초 초과'로 적는다.")
    print("\n실행 목록")
    for version, items in by_version.items():
        for _, meta in items:
            # 이 값을 남기기 전의 결과에는 없다
            last_badge = f", 마지막 배지 합 {meta['last_badge_sum']}" if "last_badge_sum" in meta else ""
            print(f"  {version} 회차 {meta['round']}: 코드 {meta['commit']}, 서버 {meta.get('servers', 1)}대, {meta['profile']}, 좋아요 {meta['likes_ok']}건, "
                  f"알림 {meta['notifications']}건, k6가 받은 푸시 {meta['pushes_received_by_k6']}건{last_badge}, 미처리 {meta['pending_outbox']}건, 정리 완료 {meta['drained']}")

    # 알림 저장까지(DB 원자료). 회차별과 판별 합산
    rows = []
    for version, items in by_version.items():
        pooled = {name: [] for name in SEGMENTS}
        for run_dir, meta in items:
            delays = db_delays(run_dir, meta)
            for seg in SEGMENTS:
                values = sorted(delays.get(seg, []))
                pooled[seg].extend(values)
                rows.append([version, meta["round"], seg, len(values),
                             fmt_ms(percentile(values, 50)), fmt_ms(percentile(values, 95)),
                             fmt_ms(percentile(values, 99)), fmt_ms(values[-1] if values else None)])
        for seg in SEGMENTS:
            values = sorted(pooled[seg])
            rows.append([version, "전체", seg, len(values),
                         fmt_ms(percentile(values, 50)), fmt_ms(percentile(values, 95)),
                         fmt_ms(percentile(values, 99)), fmt_ms(values[-1] if values else None)])
    print_table("알림 저장까지 지연, DB 원자료 (알림 저장 시각 - outbox.createdAt, ms, 워밍업 제외)",
                ["판", "회차", "구간", "건수", "p50", "p95", "p99", "최대"], rows)

    # 단계별(Prometheus). 판별 합산은 버킷 증가분을 더한다
    rows = []
    for version, items in by_version.items():
        stats = [stage_stats(run_dir, meta) for run_dir, meta in items]
        for stage in STAGES:
            for seg in SEGMENTS:
                merged = {}
                for stat in stats:
                    entry = stat[(stage, seg)]
                    for bound, inc in entry["buckets"]:
                        merged[bound] = merged.get(bound, 0.0) + inc
                buckets = sorted(merged.items())
                count = buckets[-1][1] if buckets else 0
                rows.append([version, stage, seg, int(count),
                             ms(histogram_quantile(0.5, buckets)), ms(histogram_quantile(0.95, buckets)),
                             ms(histogram_quantile(0.99, buckets))])
    print_table("단계별 지연, Prometheus histogram (ms, 회차 합산, 워밍업 제외, 기록된 시각 기준, 5초 간격 근사)",
                ["판", "단계", "구간", "건수", "p50", "p95", "p99"], rows)

    print("\n밀린 알림이 다 빠진 시각(몰림 끝 기준 초)과 그동안 저장 속도(건/s)")
    for version, items in by_version.items():
        finishes, rates = [], []
        for run_dir, meta in items:
            finish, rate = drain_stats(run_dir, meta)
            finishes.append(finish)
            if rate is not None:
                rates.append(rate)
            print(f"  {version} 회차 {meta['round']}: {finish:.1f}초, {'-' if rate is None else f'{rate:.1f}'}건/s")
        rate_text = f"{sum(rates) / len(rates):.1f}건/s (범위 {min(rates):.1f}~{max(rates):.1f})" if rates else "-"
        print(f"  {version} 전체: 평균 {sum(finishes) / len(finishes):.1f}초 (범위 {min(finishes):.1f}~{max(finishes):.1f}), 평균 {rate_text}")

    for run_dir, meta in runs:
        push_report(run_dir, meta)

    # Kafka 소비자 lag
    for run_dir, meta in runs:
        lag_path = run_dir / "prom-kafka-lag.json"
        if not lag_path.exists():
            continue
        result = json.loads(lag_path.read_text())["data"]["result"]
        peak = max((float(v) for item in result for _, v in item["values"] if v != "NaN"), default=None)
        if peak is not None:
            print(f"\n{meta['version']} 회차 {meta['round']}: 소비자 lag 최대 {peak:.0f}건 "
                  f"(시리즈 {len(result)}개: {sorted({i['metric']['__name__'] for i in result})})")


if __name__ == "__main__":
    main()
