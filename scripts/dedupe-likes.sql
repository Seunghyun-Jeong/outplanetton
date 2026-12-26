-- 기존 MySQL의 post_like, comment_like에서 중복 좋아요를 지우고 유니크 제약을 추가한다.
--
-- 같은 사람이 같은 글(댓글)에 동시에 좋아요를 누르면 두 행이 생길 수 있었다. ddl-auto=update는 중복이 있으면
-- 유니크 제약을 추가하지 못하는데도 오류나 경고 없이 앱이 뜨므로, 새 코드를 띄우기 전에 기존 DB에서 실행한다.
-- 새 코드는 제약이 있어야 중복을 막는다. 새로 만드는 DB에는 필요 없다(다시 실행해도 된다).
--
-- 지우기와 제약 추가 사이에 중복이 새로 생기지 않도록 본 앱을 내리고 실행한다. 생기면 제약 추가가 실패하니 다시 실행한다.
-- 중복 중에서는 id가 가장 작은 행(처음 누른 것)만 남긴다. 지우기 전에 중복인 (사용자, 대상) 수를 보여 준다.
--
-- 실행: mysql -u <사용자> -p <DB 이름> < scripts/dedupe-likes.sql

SELECT COUNT(*) AS duplicated_post_likes
FROM (SELECT user_id, post_id FROM post_like GROUP BY user_id, post_id HAVING COUNT(*) > 1) d;

DELETE later FROM post_like later
JOIN post_like first ON first.user_id = later.user_id AND first.post_id = later.post_id AND first.id < later.id;

SET @statement = IF(EXISTS(
    SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'post_like' AND CONSTRAINT_NAME = 'uk_post_like_user_post'
), 'DO 0', 'ALTER TABLE post_like ADD CONSTRAINT uk_post_like_user_post UNIQUE (user_id, post_id)');
PREPARE add_unique_key FROM @statement;
EXECUTE add_unique_key;
DEALLOCATE PREPARE add_unique_key;

SELECT COUNT(*) AS duplicated_comment_likes
FROM (SELECT user_id, comment_id FROM comment_like GROUP BY user_id, comment_id HAVING COUNT(*) > 1) d;

DELETE later FROM comment_like later
JOIN comment_like first ON first.user_id = later.user_id AND first.comment_id = later.comment_id AND first.id < later.id;

SET @statement = IF(EXISTS(
    SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'comment_like' AND CONSTRAINT_NAME = 'uk_comment_like_user_comment'
), 'DO 0', 'ALTER TABLE comment_like ADD CONSTRAINT uk_comment_like_user_comment UNIQUE (user_id, comment_id)');
PREPARE add_unique_key FROM @statement;
EXECUTE add_unique_key;
DEALLOCATE PREPARE add_unique_key;
