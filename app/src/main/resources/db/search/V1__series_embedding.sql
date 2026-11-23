-- 분위기 검색 색인. 원본은 MySQL의 series이고, 이 표는 언제든 다시 만들 수 있는 파생 데이터다. (ADR 0001)
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE series_embedding (
    series_id   BIGINT       PRIMARY KEY,
    title       VARCHAR(100) NOT NULL,
    genre       VARCHAR(20)  NOT NULL,
    search_text TEXT         NOT NULL,
    -- CLOVA Studio 임베딩 v2의 결과가 1,024차원이다
    embedding   vector(1024) NOT NULL,
    model       VARCHAR(40)  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 키워드 검색: ILIKE '%단어%'와 similarity()를 트라이그램 인덱스로 받는다
CREATE INDEX idx_series_embedding_trgm ON series_embedding USING gin (search_text gin_trgm_ops);

-- 벡터 인덱스는 두지 않는다. 작품 1,000건은 전수 비교로 충분하다고 보고,
-- HNSW와 IVFFlat 비교는 infra/search/vector-index-experiment.sql에서 따로 한다.
