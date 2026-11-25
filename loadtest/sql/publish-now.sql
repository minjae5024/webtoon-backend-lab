-- 실험 D3, G2, G5. 정각을 기다리지 않고 알림 발송을 일으킨다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 publish-now.sql count=100
-- 구독자가 많은 작품 count개에 지금 공개되는 회차를 하나씩 넣는다. 공개 전환 작업(매분 0초)이 1분 안에 집어 가
-- 공개 이벤트를 내고, 분배와 발송이 이어진다. 출력의 publish_at을 d3-notifications.sql의 at=에 넣어 적재 수를 대조한다.
-- 정각 공개가 아니라서 목록 캐시에는 TTL만큼 늦게 보일 수 있다. 캐시 실험(A1)에는 run.sh schedule-publish를 쓴다.

SET @count = IFNULL(@count, 100);
SET @at = UTC_TIMESTAMP(6);

SET @sql = CONCAT('
INSERT INTO episode (series_id, episode_no, title, content_url, price, publish_at, status)
SELECT s.series_id, m.next_no, ''알림 실험'', CONCAT(''/content/'', s.series_id, ''/'', m.next_no), 300, @at, ''SCHEDULED''
FROM (SELECT series_id, COUNT(*) AS subscribers FROM subscription GROUP BY series_id ORDER BY subscribers DESC LIMIT ', @count, ') s
JOIN (SELECT series_id, MAX(episode_no) + 1 AS next_no FROM episode GROUP BY series_id) m ON m.series_id = s.series_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

INSERT INTO episode_stat (episode_id) SELECT id FROM episode WHERE publish_at = @at;

SELECT DATE_FORMAT(@at, '%Y-%m-%d %H:%i:%s.%f') AS publish_at,
       (SELECT COUNT(*) FROM episode WHERE publish_at = @at) AS episodes,
       (SELECT COUNT(*) FROM subscription s JOIN episode e ON e.series_id = s.series_id WHERE e.publish_at = @at) AS expected_notifications;
