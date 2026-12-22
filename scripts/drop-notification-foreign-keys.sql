-- 기존 MySQL의 notification 테이블에 남은 외래 키를 모두 지운다.
--
-- 알림은 회원, 글, 댓글을 id로만 담고 대상이 지워지면 삭제 이벤트를 받아 뒤늦게 지운다.
-- ddl-auto=update는 예전에 만든 외래 키를 지우지 않아서, 그대로 두면 알림이 달린 글, 댓글, 회원을 지울 때
-- 외래 키 오류가 난다. 새로 만드는 DB에는 외래 키가 없으므로 기존 DB에서만 한 번 실행한다(다시 실행해도 된다).
--
-- 외래 키 이름은 Hibernate가 만든 값이라 DB마다 다를 수 있어 information_schema에서 찾아 지운다.
--
-- 실행: mysql -u <사용자> -p <DB 이름> < scripts/drop-notification-foreign-keys.sql

SET @drops = (
    SELECT GROUP_CONCAT(CONCAT('DROP FOREIGN KEY `', CONSTRAINT_NAME, '`') SEPARATOR ', ')
    FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE()
      AND TABLE_NAME = 'notification'
      AND CONSTRAINT_TYPE = 'FOREIGN KEY'
);
SET @statement = IF(@drops IS NULL, 'DO 0', CONCAT('ALTER TABLE notification ', @drops));
PREPARE drop_foreign_keys FROM @statement;
EXECUTE drop_foreign_keys;
DEALLOCATE PREPARE drop_foreign_keys;
