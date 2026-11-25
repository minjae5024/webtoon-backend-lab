-- 한 번의 공개로 기대한 알림이 모두 적재됐는지 본다. 다 되지 않았으면 오류로 끝난다(실행기가 끝날 때까지 되풀이한다).
--   poll 900 30 sql db-1 notifications-done.sql at=latest           (queue.sh 계획에서)
--   loadtest/sql.sh db-1 notifications-done.sql at=2026-11-27T13:00:00
-- at=latest는 publish-now.sql로 마지막에 넣은 공개 시각이다. 수치는 끝난 뒤 d3-notifications.sql로 남긴다.

SET @at = IF(@at = 'latest', (SELECT MAX(publish_at) FROM episode WHERE title = '알림 실험'), @at);
SET @expected = (SELECT COUNT(*) FROM subscription s JOIN episode e ON e.series_id = s.series_id WHERE e.publish_at = @at);
SET @delivered = (SELECT COUNT(*) FROM notification n JOIN episode e ON e.id = n.episode_id WHERE e.publish_at = @at);
SELECT @at AS publish_at, @expected AS expected, @delivered AS delivered;
-- 스칼라 하위 질의가 두 줄을 돌려주면 오류(1242)가 난다. 스크립트에서 SIGNAL을 쓸 수 없어 이렇게 실패를 낸다
DO IF(@expected > 0 AND @delivered >= @expected, 0, (SELECT 1 UNION SELECT 2));
