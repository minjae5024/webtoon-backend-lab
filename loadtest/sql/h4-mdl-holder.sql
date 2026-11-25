-- 실험 H4. 끝나지 않은 트랜잭션이 wallet의 메타데이터 락을 쥐고 있는 상황을 만든다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 h4-mdl-holder.sql seconds=60 &
-- 이 세션이 끝나기 전에 h4-ddl.sql을 실행하면 ALTER는 이 락을 기다린다. 그동안 뒤에 온 wallet 질의도 ALTER 뒤에 줄을 선다.
-- 실제 서비스에서는 커밋을 잊은 관리 도구 세션이나 오래 도는 배치가 이 역할을 한다.

SET @seconds = IFNULL(@seconds, 60);
BEGIN;
SELECT member_id, balance FROM wallet ORDER BY member_id LIMIT 1;
SELECT NOW(6) AS holding_since, @seconds AS seconds;
DO SLEEP(@seconds);
COMMIT;
SELECT NOW(6) AS released_at;
