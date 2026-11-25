-- 실험 F1. 앱의 주요 질의를 EXPLAIN ANALYZE로 실제로 실행해 계획과 시간을 본다. 원본(db-1)에서 실행한다.
-- 인덱스를 끄기 전(기준), 끈 뒤(f1-index.sql mode=INVISIBLE), 다시 켠 뒤에 같은 파일을 돌려 비교한다.
--   loadtest/sql.sh db-1 f1-explain.sql
-- 질의는 앱 코드와 같은 모양으로 옮겼다(catalog.CatalogQueries, catalog.EpisodePublisher, comment.CommentService,
-- notification.NotificationController). 대상 ID는 행이 가장 많은 것을 골라 차이가 잘 드러나게 한다.

SET @now = UTC_TIMESTAMP(6);
SET @series = (SELECT series_id FROM episode GROUP BY series_id ORDER BY COUNT(*) DESC LIMIT 1);
SET @episode = (SELECT episode_id FROM episode_comment GROUP BY episode_id ORDER BY COUNT(*) DESC LIMIT 1);
SET @member = (SELECT member_id FROM notification ORDER BY id DESC LIMIT 1);
SELECT @now AS now, @series AS series, @episode AS episode_with_most_comments, @member AS member_with_notification;

-- 1. 오늘 공개분 (/updates/today). 그날 0시(KST)부터 지금까지
EXPLAIN ANALYZE
SELECT e.id, e.series_id, s.title AS series_title, e.episode_no, e.title, e.price, e.publish_at
FROM episode e JOIN series s ON s.id = e.series_id
WHERE e.publish_at >= TIMESTAMP(DATE(@now + INTERVAL 9 HOUR)) - INTERVAL 9 HOUR AND e.publish_at <= @now
ORDER BY e.publish_at DESC, e.id
LIMIT 500;

-- 2. 요일별 작품 목록 첫 쪽 (/series?day=FRI). 작품마다 마지막 공개 시각을 하위 질의로 구한다
EXPLAIN ANALYZE
SELECT s.id, s.title, s.author_name, s.genre, s.publish_day, s.status,
       (SELECT MAX(e.publish_at) FROM episode e WHERE e.series_id = s.id AND e.publish_at <= @now) AS last_published_at
FROM series s
WHERE s.publish_day = 'FRI'
ORDER BY s.id
LIMIT 21 OFFSET 0;

-- 3. 회차 목록 첫 쪽 (/series/{id}/episodes)
EXPLAIN ANALYZE
SELECT e.id, e.episode_no, e.title, e.price, e.publish_at,
       COALESCE(st.view_count, 0) AS view_count, COALESCE(st.like_count, 0) AS like_count
FROM episode e
LEFT JOIN episode_stat st ON st.episode_id = e.id
WHERE e.series_id = @series AND e.publish_at <= @now
ORDER BY e.episode_no DESC
LIMIT 21 OFFSET 0;

-- 4. 공개 전환 대상 (매분 도는 작업)
EXPLAIN ANALYZE
SELECT id, series_id, publish_at FROM episode
WHERE status = 'SCHEDULED' AND publish_at <= @now
ORDER BY publish_at, id
LIMIT 500;

-- 5. 댓글 목록 (/episodes/{id}/comments)
EXPLAIN ANALYZE
SELECT id, episode_id, member_id, content, moderation_status, created_at FROM episode_comment
WHERE episode_id = @episode AND id < 9223372036854775807 AND moderation_status IN ('APPROVED', 'PENDING')
ORDER BY id DESC LIMIT 20;

-- 6. 알림 목록 (/members/me/notifications). 유니크 키 (member_id, episode_id, type)의 앞부분만 쓰고 id 순서는 따로 정렬한다
EXPLAIN ANALYZE
SELECT id, episode_id, type, created_at FROM notification
WHERE member_id = @member AND id < 9223372036854775807 ORDER BY id DESC LIMIT 20;

-- 7. 깊은 쪽: OFFSET은 앞의 90만 행을 읽고 버린다. 커서(마지막 id 다음부터)는 바로 찾아간다
EXPLAIN ANALYZE SELECT id, nickname FROM member ORDER BY id LIMIT 20 OFFSET 900000;
EXPLAIN ANALYZE SELECT id, nickname FROM member WHERE id > 900000 ORDER BY id LIMIT 20;
