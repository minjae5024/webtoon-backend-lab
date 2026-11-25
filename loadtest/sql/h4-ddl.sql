-- 실험 H4. 부하 중에 wallet(회원 100만 행, 구매가 쓰는 표)의 구조를 바꾼다. 원본(db-1)에서 실행한다.
--   loadtest/sql.sh db-1 h4-ddl.sql kind=instant      컬럼 추가, 메타데이터만 바꾼다
--   loadtest/sql.sh db-1 h4-ddl.sql kind=inplace      인덱스 추가, 표를 다시 쓰지만 쓰기를 막지 않는다(LOCK=NONE)
--   loadtest/sql.sh db-1 h4-ddl.sql kind=copy         컬럼 추가를 표 복사로. 끝날 때까지 쓰기를 막는다
--   loadtest/sql.sh db-1 h4-ddl.sql kind=cleanup      실험으로 만든 컬럼과 인덱스를 지운다
-- lwt=초를 주면 이 세션의 메타데이터 락 대기 한도(lock_wait_timeout)를 그만큼으로 둔다. 기본값은 1년이다.
-- 걸린 시간은 각 문장 아래의 (N sec)다. 복제본은 이 변경을 받은 뒤 한 줄로 다시 실행하므로 복제 지연도 함께 본다.

SET @kind = LOWER(@kind);
SET SESSION lock_wait_timeout = IFNULL(@lwt, 31536000);
SELECT @kind AS kind, @@session.lock_wait_timeout AS lock_wait_timeout, NOW(6) AS started_at;

SET @sql = CASE @kind
  WHEN 'instant' THEN 'ALTER TABLE wallet ADD COLUMN exp_note VARCHAR(20) NULL, ALGORITHM=INSTANT'
  WHEN 'inplace' THEN 'ALTER TABLE wallet ADD INDEX idx_exp_updated_at (updated_at), ALGORITHM=INPLACE, LOCK=NONE'
  WHEN 'copy' THEN 'ALTER TABLE wallet ADD COLUMN exp_copy VARCHAR(20) NULL, ALGORITHM=COPY'
  WHEN 'cleanup' THEN 'SELECT 1'
END;
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- cleanup: 있는 것만 지운다
SET @drop_note = IF(@kind = 'cleanup' AND EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'serial'
  AND table_name = 'wallet' AND column_name = 'exp_note'), 'ALTER TABLE wallet DROP COLUMN exp_note', 'SELECT 1');
PREPARE s FROM @drop_note; EXECUTE s; DEALLOCATE PREPARE s;
SET @drop_copy = IF(@kind = 'cleanup' AND EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'serial'
  AND table_name = 'wallet' AND column_name = 'exp_copy'), 'ALTER TABLE wallet DROP COLUMN exp_copy', 'SELECT 1');
PREPARE s FROM @drop_copy; EXECUTE s; DEALLOCATE PREPARE s;
SET @drop_index = IF(@kind = 'cleanup' AND EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema = 'serial'
  AND table_name = 'wallet' AND index_name = 'idx_exp_updated_at'), 'ALTER TABLE wallet DROP INDEX idx_exp_updated_at', 'SELECT 1');
PREPARE s FROM @drop_index; EXECUTE s; DEALLOCATE PREPARE s;

SELECT NOW(6) AS finished_at;
SHOW CREATE TABLE wallet;
