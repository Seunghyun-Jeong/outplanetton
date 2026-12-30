-- 차단 이벤트가 생기기 전의 차단(user_block)을 DM 앱의 차단 사본(sns_dm.dm_block)에 복사한다.
--
-- 순서
--   1. 토픽 block-events, block-events.DLT를 만든다(docker compose up -d의 kafka-init).
--   2. 알림 앱과 DM 앱을 새 코드로 띄운다. 옛 알림 앱은 새 Action(ACTOR_BLOCKED)을 읽지 못해 DLT로 보낸다.
--   3. 본 앱을 새 코드로 띄운다.
--   4. 옛 본 앱이 모두 내려간 뒤 이 스크립트를 본 앱 스키마에 접속해 실행한다. 옛 본 앱의 차단은 이벤트가 없어,
--      먼저 실행하면 그 뒤에 옛 본 앱에서 한 차단이 빠진다.
--        mysql -u root -p <본 앱 DB 이름> < scripts/copy-blocks-to-dm.sql
--
-- 다시 실행해도 안전하다. sns_dm.dm_block에 이미 있는 행은 이벤트나 지난 실행이 만든 것이라 덮지 않는다.
--
-- 버전은 차단한 회원의 지금 user.version이다. 이 뒤의 차단과 해제는 버전을 올려 보내므로 항상 더 크다.

-- DM 앱의 DmBlock과 같은 모양. DM 앱이 먼저 떴으면 이미 있다
CREATE TABLE IF NOT EXISTS sns_dm.dm_block (
    blocker_id BIGINT NOT NULL,
    blocked_id BIGINT NOT NULL,
    blocked BIT(1) NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    KEY idx_dm_block_blocked (blocked_id)
);

INSERT INTO sns_dm.dm_block (blocker_id, blocked_id, version, blocked)
SELECT b.blocker_id, b.blocked_id, u.version, 1
FROM user_block b
JOIN `user` u ON u.id = b.blocker_id
WHERE NOT EXISTS (SELECT 1 FROM sns_dm.dm_block d
                  WHERE d.blocker_id = b.blocker_id AND d.blocked_id = b.blocked_id);

-- 원본의 차단이 모두 사본에 있는지 눈으로 확인한다
SELECT 'user_block -> dm_block' AS table_name,
       (SELECT COUNT(*) FROM user_block) AS source_rows,
       (SELECT COUNT(*) FROM user_block b
          JOIN sns_dm.dm_block d ON d.blocker_id = b.blocker_id AND d.blocked_id = b.blocked_id) AS copied_rows;
