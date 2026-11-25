-- 실험 H4. 지금 메타데이터 락을 기다리는 세션을 본다. ALTER가 걸려 있는 동안 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 --root h4-locks.sql
SELECT id, user, time, state, LEFT(info, 80) AS query FROM information_schema.processlist
WHERE state LIKE '%metadata lock%' OR info LIKE 'ALTER TABLE%' ORDER BY time DESC;
SELECT COUNT(*) AS waiting_for_metadata_lock FROM information_schema.processlist WHERE state LIKE '%metadata lock%';
