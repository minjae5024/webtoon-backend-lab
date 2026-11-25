-- 실험 A1. 정각 재현(run.sh schedule-publish)으로 넣은 회차를 '오늘 공개' 목록에서 뺀다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 a1-cleanup.sql
-- 목록(/updates/today)은 그날 0시(KST)부터 공개된 회차를 500개까지 돌려준다. 재현을 시간마다 하면 101개씩 쌓여
-- 뒤의 측정일수록 목록이 커진다. 공개 시각을 하루 앞당겨 다음 재현과 22:00 실제 공개가 같은 크기의 목록에서 재게 한다.
-- 지난 하루 안에 공개된 재현 회차만 옮기므로 되풀이해도 같은 회차를 두 번 옮기지 않는다.

UPDATE episode SET publish_at = publish_at - INTERVAL 1 DAY
WHERE title LIKE '정시 공개 실험 %' AND publish_at > UTC_TIMESTAMP() - INTERVAL 1 DAY AND publish_at <= UTC_TIMESTAMP();
SELECT ROW_COUNT() AS moved;
