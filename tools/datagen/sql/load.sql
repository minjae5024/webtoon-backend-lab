-- 생성기 결과(TSV)를 비어 있는 스키마에 적재한다. 스키마는 Flyway V1이 만든다.
-- load.sh가 결과 폴더를 /data에 연결한 mysql 클라이언트 컨테이너에서 실행한다.
-- 다시 실행할 수 있도록 대상 표를 먼저 비운다.

SET SESSION unique_checks = 0;

TRUNCATE TABLE member;
TRUNCATE TABLE wallet;
TRUNCATE TABLE wallet_ledger;
TRUNCATE TABLE series;
TRUNCATE TABLE episode;
TRUNCATE TABLE subscription;
TRUNCATE TABLE episode_like;
TRUNCATE TABLE episode_stat;
TRUNCATE TABLE episode_comment;

LOAD DATA LOCAL INFILE '/data/member.tsv' INTO TABLE member CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (id, nickname, created_at);

LOAD DATA LOCAL INFILE '/data/wallet.tsv' INTO TABLE wallet CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (member_id, balance, version, updated_at);

LOAD DATA LOCAL INFILE '/data/wallet_ledger.tsv' INTO TABLE wallet_ledger CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (id, member_id, amount, reason, created_at);

LOAD DATA LOCAL INFILE '/data/series.tsv' INTO TABLE series CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (id, title, author_name, genre, synopsis, publish_day, status, created_at);

LOAD DATA LOCAL INFILE '/data/episode.tsv' INTO TABLE episode CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (id, series_id, episode_no, title, content_url, price, publish_at, status, created_at);

LOAD DATA LOCAL INFILE '/data/subscription.tsv' INTO TABLE subscription CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (series_id, member_id, created_at);

LOAD DATA LOCAL INFILE '/data/episode_like.tsv' INTO TABLE episode_like CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (episode_id, member_id, created_at);

LOAD DATA LOCAL INFILE '/data/episode_stat.tsv' INTO TABLE episode_stat CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (episode_id, view_count, like_count, updated_at);

-- moderation_reason은 APPROVED 댓글에서 빈 칸이다. 빈 칸을 NULL로 넣는다.
LOAD DATA LOCAL INFILE '/data/episode_comment.tsv' INTO TABLE episode_comment CHARACTER SET utf8mb4
  FIELDS TERMINATED BY '\t' ESCAPED BY '' LINES TERMINATED BY '\n'
  (id, episode_id, member_id, content, moderation_status, @reason, created_at)
  SET moderation_reason = NULLIF(@reason, '');

SET SESSION unique_checks = 1;
ANALYZE TABLE member, wallet, wallet_ledger, series, episode, subscription, episode_like, episode_stat,
  episode_comment;
