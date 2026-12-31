-- DM 앱의 스키마(sns_dm)를 만들고 본 앱 스키마의 방과 메시지를 id까지 그대로 복사한다.
-- 회원 사본(dm_member)은 user 테이블에서 채운다.
--
-- 본 앱 스키마의 원본 테이블은 지우지 않는다. 다만 chat_room, chat_message가 user를 참조하던 외래 키는 지운다.
-- 남기면 옛 DM에 참여한 회원의 탈퇴가 외래 키 때문에 실패한다. 옛 테이블에는 이 뒤의 DM이 쌓이지 않는다.
--
-- 순서
--   1. 옛 본 앱을 모두 끈다. 켜 둔 채 복사하면 그 뒤에 보낸 DM이 빠지고, 옛 앱과 DM 앱이 회원 이벤트를 나눠 가져간다.
--   2. 이 스크립트를 본 앱 스키마에 접속해 실행한다.
--        mysql -u root -p <본 앱 DB 이름> < scripts/split-dm-schema.sql
--   3. DM 앱 계정을 만든다. 비밀번호가 들어가므로 파일에 적지 않고 직접 입력한다.
--        CREATE USER 'sns_dm'@'%' IDENTIFIED BY '<비밀번호>';
--        GRANT ALL PRIVILEGES ON sns_dm.* TO 'sns_dm'@'%';
--      만든 계정을 secrets.properties의 DM_DB_USERNAME, DM_DB_PASSWORD에 적는다.
--   4. 새 코드의 앱들(본 앱, 알림 앱, DM 앱)을 띄운다.
--
-- 다시 실행해도 안전하다. sns_dm이 이미 있으면 CREATE DATABASE에서 실패하고 아무것도 바꾸지 않는다(mysql은 오류가 난
-- 자리에서 멈춘다). DM 앱이 그 뒤에 저장한 내용을 옛 테이블로 덮지 않는다. 중간에 실패해 sns_dm이 일부만 남았다면
-- 지우고(DROP DATABASE sns_dm; 원본은 그대로다) 원인을 고친 뒤 다시 실행한다.

-- user.version, user.token_version, user.withdrawal_requested_at 컬럼이 없는 오래된 DB면 아무것도 만들기 전에 여기서 멈춘다.
-- 이때는 본 앱을 한 번 띄웠다가 끈 뒤(컬럼이 생긴다) 다시 실행한다
SELECT version, token_version, withdrawal_requested_at FROM `user` LIMIT 0;

CREATE DATABASE sns_dm;

CREATE TABLE sns_dm.chat_room LIKE chat_room;
CREATE TABLE sns_dm.chat_message LIKE chat_message;
-- LIKE는 외래 키를 복사하지 않는다
ALTER TABLE sns_dm.chat_message ADD FOREIGN KEY (room_id) REFERENCES sns_dm.chat_room (id);

INSERT INTO sns_dm.chat_room SELECT * FROM chat_room;
INSERT INTO sns_dm.chat_message SELECT * FROM chat_message;

-- DM 앱의 DmMember와 같은 모양. 나누기 전 DB에 dm_member가 없을 수 있어 LIKE로 만들지 않는다
CREATE TABLE sns_dm.dm_member (
    id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    username VARCHAR(10),
    profile_image_url VARCHAR(255),
    suspended_until DATETIME(6),
    withdrawn BIT(1) NOT NULL,
    token_version BIGINT NOT NULL DEFAULT 0,
    withdrawal_pending BIT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

INSERT INTO sns_dm.dm_member (id, version, username, profile_image_url, suspended_until, withdrawn, token_version,
                              withdrawal_pending)
SELECT id, version, username, profile_image_url, suspended_until, 0, token_version, withdrawal_requested_at IS NOT NULL
FROM `user`;

-- 외래 키 이름은 Hibernate가 만든 값이라 DB마다 다를 수 있어 information_schema에서 찾아 지운다
SET @drops = (
    SELECT GROUP_CONCAT(DISTINCT CONCAT('DROP FOREIGN KEY `', CONSTRAINT_NAME, '`') SEPARATOR ', ')
    FROM information_schema.KEY_COLUMN_USAGE
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_room' AND REFERENCED_TABLE_NAME = 'user'
);
SET @statement = IF(@drops IS NULL, 'DO 0', CONCAT('ALTER TABLE chat_room ', @drops));
PREPARE drop_foreign_keys FROM @statement;
EXECUTE drop_foreign_keys;
DEALLOCATE PREPARE drop_foreign_keys;

SET @drops = (
    SELECT GROUP_CONCAT(DISTINCT CONCAT('DROP FOREIGN KEY `', CONSTRAINT_NAME, '`') SEPARATOR ', ')
    FROM information_schema.KEY_COLUMN_USAGE
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_message' AND REFERENCED_TABLE_NAME = 'user'
);
SET @statement = IF(@drops IS NULL, 'DO 0', CONCAT('ALTER TABLE chat_message ', @drops));
PREPARE drop_foreign_keys FROM @statement;
EXECUTE drop_foreign_keys;
DEALLOCATE PREPARE drop_foreign_keys;

-- 원본과 복사본의 건수가 같은지 눈으로 확인한다
SELECT 'chat_room' AS table_name,
       (SELECT COUNT(*) FROM chat_room) AS source_rows,
       (SELECT COUNT(*) FROM sns_dm.chat_room) AS copied_rows
UNION ALL
SELECT 'chat_message',
       (SELECT COUNT(*) FROM chat_message),
       (SELECT COUNT(*) FROM sns_dm.chat_message)
UNION ALL
SELECT 'user -> dm_member',
       (SELECT COUNT(*) FROM `user`),
       (SELECT COUNT(*) FROM sns_dm.dm_member);
