-- 기존 MySQL(sns_db)의 회원을 DM 회원 사본(dm_member)으로 채우고, DM 테이블이 user를 참조하던 옛 외래 키를 지운다.
--
-- 순서: 1) docker compose up -d로 member-events 토픽을 만든다 2) 옛 본 앱을 모두 내린다 3) 새 코드의 본 앱을 띄워
-- dm_member 테이블과 user.version 컬럼이 생기게 한다 4) 이 스크립트를 실행한다.
-- 롤링 배포하지 않는 이유: 옛 릴레이는 topic을 몰라 회원 이벤트를 알림 토픽으로 보내고 처리됨으로 적으며,
-- 옛 서버가 고친 회원은 버전이 오르지 않아 이 스크립트로도 복구되지 않는다.
-- 실행하기 전에는 기존 회원과의 DM이 404가 되고, 외래 키가 남은 DB에서는 DM을 쓴 회원의 탈퇴가 실패한다
-- (탈퇴는 회원을 먼저 지우고 방과 메시지는 이벤트를 받은 뒤에 지운다). 새로 만드는 DB에는 필요 없다.
--
-- 다시 실행해도 된다. 그 사이 회원 이벤트로 생긴 더 새 사본은 덮어쓰지 않고, 탈퇴한 사본은 되살리지 않는다.
-- chat_message.room_id가 chat_room을 참조하는 외래 키는 DM 안의 것이라 남긴다.
--
-- 실행: mysql -u <사용자> -p <DB 이름> < scripts/copy-dm-members.sql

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

UPDATE dm_member m JOIN `user` u ON u.id = m.id
SET m.version = u.version, m.username = u.username, m.profile_image_url = u.profile_image_url,
    m.suspended_until = u.suspended_until
WHERE m.withdrawn = 0 AND m.version < u.version;

INSERT INTO dm_member (id, version, username, profile_image_url, suspended_until, withdrawn)
SELECT u.id, u.version, u.username, u.profile_image_url, u.suspended_until, 0
FROM `user` u
WHERE NOT EXISTS (SELECT 1 FROM dm_member m WHERE m.id = u.id);

-- 회원 수와 "탈퇴하지 않은 사본" 수가 같아야 한다. 탈퇴 반영 전이면 사본이 더 많을 수 있다
SELECT (SELECT COUNT(*) FROM `user`) AS members,
       (SELECT COUNT(*) FROM dm_member WHERE withdrawn = 0) AS copies,
       (SELECT COUNT(*) FROM dm_member WHERE withdrawn = 1) AS withdrawn_copies;
