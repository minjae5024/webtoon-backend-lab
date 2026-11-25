-- 실험 F1. 조회용 인덱스를 끄고(INVISIBLE) 켠다(VISIBLE). 원본(db-1)에서 실행하고 복제본에도 따라간다.
--   loadtest/sql.sh db-1 f1-index.sql mode=INVISIBLE
--   loadtest/sql.sh db-1 f1-index.sql mode=VISIBLE
-- 보이지 않는 인덱스는 지우지 않고 옵티마이저만 쓰지 않는다. 메타데이터만 바꾸므로 바로 끝나고 되돌리기도 바로 된다.
-- 끈 채로 mixed 부하를 같은 조건으로 돌려 앱의 응답 시간이 어떻게 바뀌는지도 본다.

SET @mode = IF(@mode IN ('INVISIBLE', 'VISIBLE'), @mode, NULL);
SELECT IF(@mode IS NULL, 'mode=INVISIBLE 또는 mode=VISIBLE을 준다', CONCAT('인덱스를 ', @mode, '로')) AS action;

SET @sql = CONCAT('ALTER TABLE episode ALTER INDEX idx_episode_publish_at ', @mode);
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = CONCAT('ALTER TABLE episode ALTER INDEX idx_episode_status_publish_at ', @mode);
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
SET @sql = CONCAT('ALTER TABLE episode_comment ALTER INDEX idx_comment_episode ', @mode);
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT table_name, index_name, is_visible FROM information_schema.statistics
WHERE table_schema = 'serial' AND index_name IN ('idx_episode_publish_at', 'idx_episode_status_publish_at', 'idx_comment_episode')
GROUP BY table_name, index_name, is_visible;
