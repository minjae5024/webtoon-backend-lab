-- 실험 H5. InnoDB 버퍼 풀 크기를 실행 중에 바꾼다. 원본과 복제본 각각에서 --root로 실행한다.
--   loadtest/sql.sh db-2 --root h5-buffer-pool.sql bytes=268435456     줄이기 (256MB)
--   loadtest/sql.sh db-2 --root h5-buffer-pool.sql bytes=10737418240   되돌리기 (10GB, servers.env의 MYSQL_BUFFER_POOL)
--   loadtest/sql.sh db-2 --root h5-buffer-pool.sql                     지금 값과 적중률만 본다
-- 크기는 청크(기본 128MB) 단위로 맞춰진다. 줄이면 그만큼 페이지를 내보내므로 바로 디스크 읽기가 늘어난다.

SET @bytes = IFNULL(@bytes, @@global.innodb_buffer_pool_size);
SET GLOBAL innodb_buffer_pool_size = @bytes;
DO SLEEP(3);
SHOW STATUS LIKE 'Innodb_buffer_pool_resize_status';
SELECT @@global.innodb_buffer_pool_size / 1048576 AS buffer_pool_mb,
       (SELECT SUM(data_length + index_length) / 1048576 FROM information_schema.tables WHERE table_schema = 'serial')
         AS data_and_index_mb;
-- 누적값이다. 부하 전후로 두 번 재서 차이로 적중률을 구한다: 1 - reads / read_requests
SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_buffer_pool_read_requests', 'Innodb_buffer_pool_reads');
