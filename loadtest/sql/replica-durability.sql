-- 복제본의 커밋 내구성을 바꾼다. 복제본(db-2)에서 --root로 실행한다. SET PERSIST라 MySQL을 다시 띄워도 남는다.
--   loadtest/sql.sh db-2 --root replica-durability.sql mode=relaxed   커밋마다 fsync하지 않는다(1초에 한 번)
--   loadtest/sql.sh db-2 --root replica-durability.sql mode=durable   커밋마다 fsync한다(MySQL 기본값, 원본과 같다)
--   loadtest/sql.sh db-2 --root replica-durability.sql                 지금 값만 본다
-- 본 가동 1일차에 복제본이 트랜잭션마다 redo와 binlog를 fsync하느라 초당 약 50건만 적용해 9분 넘게 밀렸다.
-- relaxed의 대가: 복제본 서버가 갑자기 죽으면 마지막 1초쯤의 적용분이 사라져 원본에서 다시 받는다.
-- 복제본을 원본으로 승격하기 전(D7)에는 durable로 되돌린다.

SET @mode = IFNULL(@mode, 'show');
SET @flush = CASE @mode WHEN 'relaxed' THEN 2 WHEN 'durable' THEN 1 ELSE @@global.innodb_flush_log_at_trx_commit END;
SET @sync = CASE @mode WHEN 'relaxed' THEN 0 WHEN 'durable' THEN 1 ELSE @@global.sync_binlog END;
SET @sql = CONCAT('SET PERSIST innodb_flush_log_at_trx_commit = ', @flush);
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = CONCAT('SET PERSIST sync_binlog = ', @sync);
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SELECT @mode AS mode, @@global.innodb_flush_log_at_trx_commit AS innodb_flush_log_at_trx_commit, @@global.sync_binlog AS sync_binlog;
