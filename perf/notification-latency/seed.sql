-- 받는 사람 200명(r001~r200)과 좋아요 누르는 사람 200명(l001~l200), 글 20,000개.
-- 글 j번의 주인은 받는 사람 (j-1)%200+1번이다. 비밀번호는 모두 Perf1234!
-- 앱이 스키마를 만든 뒤에 넣는다(run.sh). 알림 Outbox에는 아무것도 넣지 않는다.
SET SESSION cte_max_recursion_depth = 25000;

INSERT INTO `user` (username, password, role)
WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 200)
SELECT CONCAT('r', LPAD(i, 3, '0')), '$2y$10$rpb2safFoddNedPGAMRete.nyHrPDJosqE.ueCt37ZljILOwCiq/G', 'USER' FROM n
UNION ALL
SELECT CONCAT('l', LPAD(i, 3, '0')), '$2y$10$rpb2safFoddNedPGAMRete.nyHrPDJosqE.ueCt37ZljILOwCiq/G', 'USER' FROM n;

INSERT INTO post (content, user_id, created_at)
WITH RECURSIVE n(j) AS (SELECT 1 UNION ALL SELECT j + 1 FROM n WHERE j < 20000)
SELECT CONCAT('측정용 글 ', j), u.id, NOW(6)
FROM n JOIN `user` u ON u.username = CONCAT('r', LPAD((j - 1) % 200 + 1, 3, '0'));
