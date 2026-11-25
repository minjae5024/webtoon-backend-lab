-- 실험 H1. 반동기 복제(semi-synchronous)를 켜고 끈다. 원본과 복제본 양쪽에서 --root로 실행한다.
--   loadtest/sql.sh db-2 --root h1-semisync.sql side=replica mode=on
--   loadtest/sql.sh db-1 --root h1-semisync.sql side=source mode=on [timeout_ms=10000]
--   끌 때는 mode=off로 같은 두 줄
-- 켜면 원본은 커밋한 트랜잭션을 복제본이 받았다고 알려 줄 때까지(최대 timeout_ms) 클라이언트에 성공을 돌려주지 않는다.
-- 기다리는 지점은 기본값 AFTER_SYNC(바이너리 로그에 쓰고 복제본의 확인을 받은 뒤 엔진에 커밋)다.
-- 한도를 넘기면 비동기로 돌아가고 Rpl_semi_sync_source_status가 OFF가 된다.
-- SET GLOBAL로 바꾸므로 MySQL을 다시 띄우면 꺼진다. 플러그인 설치는 남는다.

SET @plugin = IF(@side = 'source', 'rpl_semi_sync_source', IF(@side = 'replica', 'rpl_semi_sync_replica', NULL));
SET @library = IF(@side = 'source', 'semisync_source.so', 'semisync_replica.so');
SELECT IF(@plugin IS NULL, 'side=source 또는 side=replica를 준다', CONCAT(@plugin, ' ', @mode)) AS action;

-- 플러그인 설치는 시스템 표(mysql.plugin)에 쓰므로 복제본의 super_read_only를 잠깐 내린다(read_only는 그대로다)
SET @was_super_read_only = @@global.super_read_only;
SET @sql = IF(@was_super_read_only, 'SET GLOBAL super_read_only = OFF', 'DO 0');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = IF(EXISTS (SELECT 1 FROM information_schema.plugins WHERE plugin_name = @plugin), 'DO 0',
  CONCAT('INSTALL PLUGIN ', @plugin, ' SONAME ''', @library, ''''));
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = IF(@was_super_read_only, 'SET GLOBAL super_read_only = ON', 'DO 0');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = CONCAT('SET GLOBAL ', @plugin, '_enabled = ', IF(@mode = 'on', 1, 0));
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = IF(@side = 'source', CONCAT('SET GLOBAL rpl_semi_sync_source_timeout = ', IFNULL(@timeout_ms, 10000)), 'DO 0');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 복제본은 받는 스레드(IO)를 다시 시작해야 반동기로 붙는다
SET @sql = IF(@side = 'replica', 'STOP REPLICA IO_THREAD', 'DO 0');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = IF(@side = 'replica', 'START REPLICA IO_THREAD', 'DO 0');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

DO SLEEP(1);
SHOW GLOBAL STATUS LIKE 'Rpl_semi_sync%status';
SHOW GLOBAL STATUS LIKE 'Rpl_semi_sync_source_clients';
