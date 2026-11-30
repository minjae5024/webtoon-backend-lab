-- 부하 시나리오가 쓸 대상 ID를 JSON 하나로 뽑는다. 복제본에서 실행한다(원본에 부하를 주지 않는다).
SELECT JSON_OBJECT(
  'memberMax', (SELECT MAX(id) FROM member),
  'series', (SELECT JSON_ARRAYAGG(id) FROM series),
  'freeEpisodes', (SELECT JSON_ARRAYAGG(id) FROM (
      SELECT id FROM episode WHERE status = 'PUBLISHED' AND price = 0 ORDER BY RAND() LIMIT 5000) t),
  -- 인기 회차: 조회수 상위의 무료 회차 20개. 같은 행에 쓰기가 몰리는 상황을 만든다
  'hotEpisodes', (SELECT JSON_ARRAYAGG(id) FROM (
      SELECT e.id FROM episode e JOIN episode_stat s ON s.episode_id = e.id
      WHERE e.status = 'PUBLISHED' AND e.price = 0 ORDER BY s.view_count DESC LIMIT 20) t),
  'paidEpisodes', (SELECT JSON_ARRAYAGG(id) FROM (
      SELECT id FROM episode WHERE status = 'PUBLISHED' AND price > 0 ORDER BY RAND() LIMIT 5000) t),
  -- 회차 10개 이상을 살 수 있는 회원
  'richMembers', (SELECT JSON_ARRAYAGG(member_id) FROM (
      SELECT member_id FROM wallet WHERE balance >= 3000 ORDER BY RAND() LIMIT 5000) t),
  -- 다음 공개 시각과 그때 공개되는 회차 (정시 공개 시나리오)
  'upcomingAt', (SELECT DATE_FORMAT(MIN(publish_at), '%Y-%m-%dT%H:%i:%sZ') FROM episode
      WHERE status = 'SCHEDULED' AND publish_at > UTC_TIMESTAMP()),
  'upcomingEpisodes', (SELECT JSON_ARRAYAGG(JSON_OBJECT('seriesId', series_id, 'episodeId', id)) FROM episode
      WHERE status = 'SCHEDULED' AND publish_at = (
        SELECT MIN(publish_at) FROM episode WHERE status = 'SCHEDULED' AND publish_at > UTC_TIMESTAMP())),
  -- 다음 공개부터 30분 안에 공개되는 회차와 그 시각 (흩어진 공개 시나리오, publish-spike PATTERN=spread)
  'upcomingSpread', (SELECT JSON_ARRAYAGG(JSON_OBJECT('seriesId', e.series_id, 'episodeId', e.id,
        'publishAt', DATE_FORMAT(e.publish_at, '%Y-%m-%dT%H:%i:%sZ'))) FROM episode e
      JOIN (SELECT MIN(publish_at) AS first_at FROM episode
            WHERE status = 'SCHEDULED' AND publish_at > UTC_TIMESTAMP()) f
        ON e.publish_at BETWEEN f.first_at AND f.first_at + INTERVAL 30 MINUTE
      WHERE e.status = 'SCHEDULED')
);
