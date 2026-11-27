-- 실험 A1. 정각 재현(run.sh schedule-publish)으로 넣은 회차를 모든 목록에서 뺀다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 a1-cleanup.sql
-- 재현 회차는 같은 작품에 번호가 더 큰 회차로 들어간다. 공개된 채 남으면 두 가지가 깨진다.
--   1. '오늘 공개' 목록(500개까지)이 재현마다 101개씩 커져 뒤의 측정일수록 응답이 커진다.
--   2. 작품의 회차 목록은 번호가 큰 순이라, 그 작품의 실제 공개(22:00) 회차가 재현 회차에 가려 맨 위에 오지 않는다.
--      정시 공개 측정의 가시성 검사(목록의 맨 위 한 건)가 실패한다(본 가동 1일차 22:00, 138건 중 129건이 가려졌다).
-- 그래서 공개를 되돌린다(공개 예정, 2099년). 목록, 오늘 공개, 대상 ID(run.sh ids는 PUBLISHED만 고른다)에서 모두 빠지고,
-- 공개 전환 작업도 건드리지 않는다. 번호는 그대로라 다음 재현은 그보다 큰 번호로 들어가 맨 위에 온다.
-- 지금까지 공개된 재현 회차를 모두 옮기므로 되풀이해도 된다.

UPDATE episode SET status = 'SCHEDULED', publish_at = '2099-01-01 00:00:00'
WHERE title LIKE '정시 공개 실험 %' AND publish_at <= UTC_TIMESTAMP();
SELECT ROW_COUNT() AS hidden,
       (SELECT COUNT(*) FROM episode WHERE title LIKE '정시 공개 실험 %' AND publish_at <= UTC_TIMESTAMP()) AS still_visible;
