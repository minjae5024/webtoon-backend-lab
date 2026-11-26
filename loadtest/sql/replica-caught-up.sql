-- 복제본이 받은 변경을 모두 적용했는지 본다. 다 적용하지 않았으면 오류로 끝난다. 복제본(db-2)에서 --root로 실행한다.
--   poll 1800 30 sql db-2 --root replica-caught-up.sql      (실행기가 묶음마다 시작 전에)
-- 받은 GTID(RECEIVED_TRANSACTION_SET)가 적용한 GTID(gtid_executed)에 모두 들어 있으면 따라잡은 것이다.
-- 받는 쪽(IO 스레드)은 네트워크로 바로 받으므로, 이것으로 원본을 따라잡았는지를 본다. 복제가 없으면(승격 뒤) 통과한다.

SET @received = (SELECT RECEIVED_TRANSACTION_SET FROM performance_schema.replication_connection_status LIMIT 1);
SET @caught_up = IF(@received IS NULL, 1, GTID_SUBSET(@received, @@global.gtid_executed));
SELECT @caught_up AS caught_up,
       (SELECT MAX(TIMESTAMPDIFF(SECOND, APPLYING_TRANSACTION_ORIGINAL_COMMIT_TIMESTAMP, NOW()))
          FROM performance_schema.replication_applier_status_by_worker
         WHERE APPLYING_TRANSACTION <> '') AS applying_lag_s;
-- 스칼라 하위 질의가 두 줄을 돌려주면 오류(1242)가 난다. 스크립트에서 SIGNAL을 쓸 수 없어 이렇게 실패를 낸다
DO IF(@caught_up = 1, 0, (SELECT 1 UNION SELECT 2));
