-- 벡터 인덱스 비교 실험: 정확 검색(전수 비교), IVFFlat, HNSW. (docs/design.md 7.3)
--
-- 작품 1,000건에서는 인덱스의 차이가 드러나지 않으므로 합성 벡터로 따로 잰다.
-- 결과는 합성 데이터임을 밝혀 docs/에 기록한다. 이 파일에는 절차만 있고 결과 수치는 없다.
--
-- 실행: psql -v rows=100000 -f vector-index-experiment.sql
-- 1,024차원 10만 건은 표만 약 400MB다. 서버 사양이 작으면 rows를 줄인다.

\set ON_ERROR_STOP on
\timing on

CREATE EXTENSION IF NOT EXISTS vector;
DROP TABLE IF EXISTS bench_vectors;
CREATE TABLE bench_vectors (id BIGINT PRIMARY KEY, embedding vector(1024) NOT NULL);

-- 0~1 균등 분포의 무작위 벡터. 실제 임베딩보다 군집이 없어 인덱스에 불리한 조건이다.
INSERT INTO bench_vectors
SELECT g, (SELECT array_agg(random())::vector(1024) FROM generate_series(1, 1024) WHERE g > 0)
FROM generate_series(1, :rows) AS g;
ANALYZE bench_vectors;

-- 질의 벡터 100개를 고정해 둔다
DROP TABLE IF EXISTS bench_queries;
CREATE TABLE bench_queries AS
SELECT q AS id, (SELECT array_agg(random())::vector(1024) FROM generate_series(1, 1024) WHERE q > 0) AS embedding
FROM generate_series(1, 100) AS q;

-- 1. 정확 검색: 인덱스 없이 전수 비교. 이 결과가 재현율의 정답이다.
DROP TABLE IF EXISTS bench_truth;
CREATE TABLE bench_truth AS
SELECT q.id AS query_id, t.id AS vector_id
FROM bench_queries q
CROSS JOIN LATERAL (SELECT b.id FROM bench_vectors b ORDER BY b.embedding <=> q.embedding LIMIT 10) t;

EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM bench_vectors ORDER BY embedding <=> (SELECT embedding FROM bench_queries WHERE id = 1) LIMIT 10;

-- 2. IVFFlat: 벡터를 lists개의 군집으로 나누고, 질의 때 probes개 군집만 본다. 데이터를 넣은 뒤에 만들어야 군집이 맞다.
--    lists는 보통 rows / 1000 정도에서 시작한다.
CREATE INDEX bench_ivfflat ON bench_vectors USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100);
SET ivfflat.probes = 10;
EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM bench_vectors ORDER BY embedding <=> (SELECT embedding FROM bench_queries WHERE id = 1) LIMIT 10;

-- 재현율@10: 정확 검색의 상위 10개 중 인덱스 검색이 찾은 비율
SELECT avg(hit)::numeric(5, 3) AS recall_at_10_ivfflat
FROM (
  SELECT q.id, count(*) FILTER (WHERE t.vector_id IS NOT NULL) / 10.0 AS hit
  FROM bench_queries q
  CROSS JOIN LATERAL (SELECT b.id FROM bench_vectors b ORDER BY b.embedding <=> q.embedding LIMIT 10) a
  LEFT JOIN bench_truth t ON t.query_id = q.id AND t.vector_id = a.id
  GROUP BY q.id
) r;
SELECT pg_size_pretty(pg_relation_size('bench_ivfflat')) AS ivfflat_size;
DROP INDEX bench_ivfflat;

-- 3. HNSW: 여러 층의 근접 그래프를 만들고 위층부터 내려가며 찾는다. 만들기는 느리고 크지만 질의가 빠르고 재현율이 높다.
SET maintenance_work_mem = '1GB';
CREATE INDEX bench_hnsw ON bench_vectors USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);
SET hnsw.ef_search = 40;
EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM bench_vectors ORDER BY embedding <=> (SELECT embedding FROM bench_queries WHERE id = 1) LIMIT 10;

SELECT avg(hit)::numeric(5, 3) AS recall_at_10_hnsw
FROM (
  SELECT q.id, count(*) FILTER (WHERE t.vector_id IS NOT NULL) / 10.0 AS hit
  FROM bench_queries q
  CROSS JOIN LATERAL (SELECT b.id FROM bench_vectors b ORDER BY b.embedding <=> q.embedding LIMIT 10) a
  LEFT JOIN bench_truth t ON t.query_id = q.id AND t.vector_id = a.id
  GROUP BY q.id
) r;
SELECT pg_size_pretty(pg_relation_size('bench_hnsw')) AS hnsw_size;

-- 정리
DROP TABLE bench_truth;
DROP TABLE bench_queries;
DROP TABLE bench_vectors;
