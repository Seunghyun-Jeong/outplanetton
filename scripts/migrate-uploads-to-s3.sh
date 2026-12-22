#!/usr/bin/env bash
# 서버 디스크에 있던 업로드 사진(uploads/)을 S3 호환 저장소로 복사한다. AWS CLI가 있어야 한다.
#
#   scripts/migrate-uploads-to-s3.sh uploads
#
# 파일명을 그대로 키로 써서 DB의 /uploads/파일명이 고치지 않아도 열린다.
# 원본은 읽기만 하고, 저장소의 객체는 지우지 않는다(--delete를 쓰면 옮긴 뒤 새로 올라온 사진이 지워진다).
# 여러 번 돌려도 된다. 끝에 원본의 모든 파일이 같은 크기로 있는지 확인하고, 하나라도 없으면 실패한다.
#
# 접속 값은 환경변수로 바꾼다. 기본값은 docker-compose.yml의 로컬 저장소다
#   S3_ENDPOINT, S3_BUCKET, S3_ACCESS_KEY, S3_SECRET_KEY
set -euo pipefail

if [ $# -ne 1 ]; then
  echo "사용법: $0 <원본 폴더>" >&2
  exit 1
fi
SOURCE=${1%/}
if [ ! -d "$SOURCE" ]; then
  echo "폴더가 없음: $SOURCE" >&2
  exit 1
fi

ENDPOINT=${S3_ENDPOINT:-http://127.0.0.1:8333}
BUCKET=${S3_BUCKET:-sns-uploads}
export AWS_ACCESS_KEY_ID=${S3_ACCESS_KEY:-sns-local}
export AWS_SECRET_ACCESS_KEY=${S3_SECRET_KEY:-sns-local-secret}
export AWS_DEFAULT_REGION=us-east-1
# 셸에 남아 있는 AWS 계정 설정이 섞이지 않게 한다
unset AWS_SESSION_TOKEN AWS_PROFILE

aws --endpoint-url "$ENDPOINT" s3 sync "$SOURCE" "s3://$BUCKET" --exclude "*.DS_Store" --only-show-errors

# 셸 로케일이 UTF-8이 아니면 AWS CLI가 한글 파일명을 출력하다가 죽는다
export LC_ALL=en_US.UTF-8

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# 파일마다 묻지 않고 목록을 한 번에 받는다(CLI가 끝 페이지까지 넘긴다). 한 줄은 "크기<탭>키"
aws --endpoint-url "$ENDPOINT" s3api list-objects-v2 --bucket "$BUCKET" \
  --query 'Contents[].[Size,Key]' --output text > "$WORK/remote"

find -L "$SOURCE" -type f ! -name .DS_Store -print0 | while IFS= read -r -d '' file; do
  printf '%s\t%s\n' $(($(wc -c < "$file"))) "${file#"$SOURCE"/}"
done > "$WORK/local"

total=$(($(wc -l < "$WORK/local")))
# 파일명은 정렬 규칙이 아니라 바이트 그대로 비교한다(LC_ALL=C)
LC_ALL=C awk -F '\t' '
  FILENAME == ARGV[1] { size[$2] = $1; next }
  !($2 in size) { print "확인 실패: " $2 " (원본 " $1 " 바이트, 저장소 없음)"; next }
  size[$2] != $1 { print "확인 실패: " $2 " (원본 " $1 " 바이트, 저장소 " size[$2] ")" }
' "$WORK/remote" "$WORK/local" > "$WORK/failed"
failed=$(($(wc -l < "$WORK/failed")))

if [ "$failed" -ne 0 ]; then
  cat "$WORK/failed" >&2
  echo "$total 개 중 $failed 개가 저장소에 없거나 크기가 다름" >&2
  exit 1
fi
echo "$total 개 모두 s3://$BUCKET 에 있음"
