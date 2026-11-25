-- 실험 D3. 한 번의 공개로 적재된 알림 수가 그 작품들의 구독자 수와 같은지 본다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 d3-notifications.sql at='2026-11-27 13:00:00'     (공개 시각, UTC)
-- 같으면 빠짐없이 한 번씩 적재된 것이다. 중복은 유니크 키가 막으므로 여기서는 0이고,
-- 막힌 횟수는 앱 지표 notification_duplicate_skipped_total(Grafana "알림 적재와 푸시")로 본다.
-- at=latest는 publish-now.sql로 마지막에 넣은 공개 시각이다(실행기는 출력을 받아 넘길 수 없어 이것을 쓴다).

SET @at = IF(@at = 'latest', (SELECT MAX(publish_at) FROM episode WHERE title = '알림 실험'), @at);

SELECT
  @at AS publish_at,
  (SELECT COUNT(*) FROM episode WHERE publish_at = @at) AS episodes,
  (SELECT COUNT(*) FROM subscription s JOIN episode e ON e.series_id = s.series_id WHERE e.publish_at = @at) AS expected,
  (SELECT COUNT(*) FROM notification n JOIN episode e ON e.id = n.episode_id WHERE e.publish_at = @at) AS delivered,
  (SELECT MIN(n.created_at) FROM notification n JOIN episode e ON e.id = n.episode_id WHERE e.publish_at = @at) AS first_at,
  (SELECT MAX(n.created_at) FROM notification n JOIN episode e ON e.id = n.episode_id WHERE e.publish_at = @at) AS last_at;
