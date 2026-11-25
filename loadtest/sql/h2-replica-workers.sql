-- 실험 H2. 복제본이 원본의 변경을 적용하는 스레드 수를 바꾼다. 복제본(db-2)에서 --root로 실행한다.
--   loadtest/sql.sh db-2 --root h2-replica-workers.sql workers=1
--   loadtest/sql.sh db-2 --root h2-replica-workers.sql workers=4    (MySQL 8.4 기본값)
--   loadtest/sql.sh db-2 --root h2-replica-workers.sql workers=8
-- 적용 스레드만 잠깐 멈췄다 다시 시작한다. 받는 스레드(IO)는 계속 돌므로 그사이 변경을 잃지 않는다.

STOP REPLICA SQL_THREAD;
SET GLOBAL replica_parallel_workers = IFNULL(@workers, 4);
START REPLICA SQL_THREAD;
SELECT @@global.replica_parallel_workers AS workers, @@global.replica_preserve_commit_order AS preserve_commit_order;
SELECT service_state FROM performance_schema.replication_applier_status;
SELECT worker_id, service_state, last_error_message FROM performance_schema.replication_applier_status_by_worker;
