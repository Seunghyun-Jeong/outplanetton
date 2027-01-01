-- 기존 MySQL의 report에서 중복 대기 신고를 지우고 pending_marker 컬럼과 유니크 제약을 추가한다.
--
-- 같은 사람이 같은 대상을 동시에 신고하면 대기 신고가 두 건 이상 생길 수 있었다. ddl-auto=update는 중복이 있으면
-- 유니크 제약을 추가하지 못하는데도 오류나 경고 없이 앱이 뜨므로, 새 코드를 띄우기 전에 기존 DB에서 실행한다.
-- 새 코드는 제약이 있어야 중복을 막는다. 새로 만드는 DB에는 필요 없다(다시 실행해도 된다).
--
-- 지우기와 제약 추가 사이에 중복이 새로 생기지 않도록 본 앱을 내리고 실행한다. 생기면 제약 추가가 실패하니 다시 실행한다.
-- 중복 중에서는 id가 가장 작은 대기 신고(처음 신고한 것)만 남긴다. 반려로 바꾸면 신고자의 반려 비율이 올라가므로 지운다.
-- 처리된 신고는 건드리지 않는다. 지우기 전에 중복인 (신고자, 대상) 수를 보여 준다.
--
-- 실행: mysql -u <사용자> -p <DB 이름> < scripts/dedupe-reports.sql

SELECT COUNT(*) AS duplicated_pending_reports
FROM (SELECT reporter_id, target_user_id FROM report WHERE status = 'PENDING'
      GROUP BY reporter_id, target_user_id HAVING COUNT(*) > 1) d;

DELETE later FROM report later
JOIN report first ON first.reporter_id = later.reporter_id AND first.target_user_id = later.target_user_id
    AND first.status = 'PENDING' AND first.id < later.id
WHERE later.status = 'PENDING';

SET @statement = IF(EXISTS(
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'report' AND COLUMN_NAME = 'pending_marker'
), 'DO 0', 'ALTER TABLE report ADD COLUMN pending_marker integer generated always as (case when status = ''PENDING'' then 1 end)');
PREPARE add_column FROM @statement;
EXECUTE add_column;
DEALLOCATE PREPARE add_column;

SET @statement = IF(EXISTS(
    SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'report' AND CONSTRAINT_NAME = 'uk_report_pending'
), 'DO 0', 'ALTER TABLE report ADD CONSTRAINT uk_report_pending UNIQUE (reporter_id, target_user_id, pending_marker)');
PREPARE add_unique_key FROM @statement;
EXECUTE add_unique_key;
DEALLOCATE PREPARE add_unique_key;
