-- 알림 앱의 스키마(sns_notification)를 만들고 본 앱 스키마의 알림 테이블을 id까지 그대로 복사한다.
--
-- 본 앱 스키마의 원본은 지우지 않는다. 되돌릴 때 옛 코드를 그대로 띄울 수 있게 남긴다.
--
-- 순서
--   1. 본 앱을 끈다. 켜 둔 채 복사하면 그 뒤에 저장된 알림이 빠진다.
--   2. 이 스크립트를 본 앱 스키마에 접속해 실행한다.
--        mysql -u root -p <본 앱 DB 이름> < scripts/split-notification-schema.sql
--   3. 알림 앱 계정을 만든다. 비밀번호가 들어가므로 파일에 적지 않고 직접 입력한다.
--        CREATE USER 'sns_notification'@'%' IDENTIFIED BY '<비밀번호>';
--        GRANT ALL PRIVILEGES ON sns_notification.* TO 'sns_notification'@'%';
--      만든 계정을 secrets.properties의 NOTIFICATION_DB_USERNAME, NOTIFICATION_DB_PASSWORD에 적는다.
--   4. 두 앱을 띄운다. 복사하지 않는 shedlock 테이블은 알림 앱이 만든다.
--
-- sns_notification이 이미 있으면 첫 문장에서 실패하고 아무것도 바꾸지 않는다. mysql은 오류가 난 자리에서 멈춘다.
--
-- 원본 테이블 4개 중 하나라도 없으면 중간에 실패해 sns_notification이 일부만 남는다. 이때는 이 스크립트가 만든
-- sns_notification을 지우고(DROP DATABASE sns_notification; 원본은 그대로다), 빠진 테이블은 나누기 전 코드(f2fa5c3)로
-- 앱을 한 번 띄워 만든 뒤 다시 실행한다.

CREATE DATABASE sns_notification;

CREATE TABLE sns_notification.notification LIKE notification;
CREATE TABLE sns_notification.processed_notification_event LIKE processed_notification_event;
CREATE TABLE sns_notification.notification_latest_action LIKE notification_latest_action;
CREATE TABLE sns_notification.deleted_notification_target LIKE deleted_notification_target;

INSERT INTO sns_notification.notification SELECT * FROM notification;
INSERT INTO sns_notification.processed_notification_event SELECT * FROM processed_notification_event;
INSERT INTO sns_notification.notification_latest_action SELECT * FROM notification_latest_action;
INSERT INTO sns_notification.deleted_notification_target SELECT * FROM deleted_notification_target;

-- 원본과 복사본의 건수가 같은지 눈으로 확인한다
SELECT 'notification' AS table_name,
       (SELECT COUNT(*) FROM notification) AS source_rows,
       (SELECT COUNT(*) FROM sns_notification.notification) AS copied_rows
UNION ALL
SELECT 'processed_notification_event',
       (SELECT COUNT(*) FROM processed_notification_event),
       (SELECT COUNT(*) FROM sns_notification.processed_notification_event)
UNION ALL
SELECT 'notification_latest_action',
       (SELECT COUNT(*) FROM notification_latest_action),
       (SELECT COUNT(*) FROM sns_notification.notification_latest_action)
UNION ALL
SELECT 'deleted_notification_target',
       (SELECT COUNT(*) FROM deleted_notification_target),
       (SELECT COUNT(*) FROM sns_notification.deleted_notification_target);
