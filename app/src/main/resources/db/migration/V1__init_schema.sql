-- 초기 스키마. 설계 근거는 docs/design.md 4.1, 외래 키를 두지 않는 이유는 docs/adr/0003 참고.
-- 시각 컬럼은 전부 UTC로 저장한다.

CREATE TABLE member (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    nickname   VARCHAR(40) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE TABLE series (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    title       VARCHAR(100) NOT NULL,
    author_name VARCHAR(50)  NOT NULL,
    genre       VARCHAR(20)  NOT NULL,
    synopsis    TEXT         NOT NULL,
    publish_day CHAR(3)      NOT NULL COMMENT 'MON..SUN',
    status      VARCHAR(20)  NOT NULL COMMENT 'ONGOING, COMPLETED',
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_series_publish_day (publish_day)
) ENGINE = InnoDB;

CREATE TABLE episode (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    series_id   BIGINT       NOT NULL,
    episode_no  INT          NOT NULL,
    title       VARCHAR(100) NOT NULL,
    content_url VARCHAR(255) NOT NULL,
    price       INT          NOT NULL DEFAULT 0 COMMENT '0이면 무료',
    publish_at  DATETIME(6)  NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'SCHEDULED' COMMENT 'SCHEDULED, PUBLISHED',
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_episode_series_no (series_id, episode_no),
    -- 조회: 공개 여부는 publish_at <= 현재 시각으로 판정한다
    KEY idx_episode_publish_at (publish_at),
    -- 상태 전환 작업: status = 'SCHEDULED' AND publish_at <= 현재 시각
    KEY idx_episode_status_publish_at (status, publish_at),
    CONSTRAINT ck_episode_price CHECK (price >= 0)
) ENGINE = InnoDB;

CREATE TABLE subscription (
    series_id  BIGINT      NOT NULL,
    member_id  BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    -- 알림 분배가 작품 기준으로 구독자를 범위 조회하므로 series_id를 앞에 둔다
    PRIMARY KEY (series_id, member_id),
    KEY idx_subscription_member (member_id)
) ENGINE = InnoDB;

CREATE TABLE wallet (
    member_id  BIGINT      NOT NULL,
    balance    BIGINT      NOT NULL DEFAULT 0,
    version    BIGINT      NOT NULL DEFAULT 0 COMMENT '낙관적 락',
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (member_id),
    CONSTRAINT ck_wallet_balance CHECK (balance >= 0)
) ENGINE = InnoDB;

CREATE TABLE wallet_ledger (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    member_id   BIGINT      NOT NULL,
    amount      BIGINT      NOT NULL COMMENT '충전은 양수, 차감은 음수',
    reason      VARCHAR(20) NOT NULL COMMENT 'CHARGE, PURCHASE',
    purchase_id BIGINT      NULL,
    created_at  DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_wallet_ledger_member (member_id, id)
) ENGINE = InnoDB;

CREATE TABLE purchase (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    member_id  BIGINT      NOT NULL,
    episode_id BIGINT      NOT NULL,
    price      INT         NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    -- 같은 회차 중복 구매의 마지막 방어선
    UNIQUE KEY uk_purchase_member_episode (member_id, episode_id)
) ENGINE = InnoDB;

CREATE TABLE idempotency_record (
    member_id       BIGINT      NOT NULL,
    idempotency_key VARCHAR(64) NOT NULL,
    request_hash    CHAR(64)    NOT NULL COMMENT 'SHA-256 hex',
    status          VARCHAR(20) NOT NULL COMMENT 'IN_PROGRESS, COMPLETED',
    response_code   SMALLINT    NULL,
    response_body   TEXT        NULL,
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (member_id, idempotency_key),
    KEY idx_idempotency_created_at (created_at)
) ENGINE = InnoDB;

CREATE TABLE episode_stat (
    episode_id BIGINT      NOT NULL,
    view_count BIGINT      NOT NULL DEFAULT 0,
    like_count BIGINT      NOT NULL DEFAULT 0,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (episode_id)
) ENGINE = InnoDB;

CREATE TABLE episode_view_bucket (
    bucket_start DATETIME NOT NULL COMMENT '분 단위 버킷의 시작 시각',
    episode_id   BIGINT   NOT NULL,
    view_count   BIGINT   NOT NULL,
    -- 같은 버킷을 두 번 반영하지 못하게 하는 근거
    PRIMARY KEY (bucket_start, episode_id)
) ENGINE = InnoDB;

CREATE TABLE episode_like (
    episode_id BIGINT      NOT NULL,
    member_id  BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (episode_id, member_id)
) ENGINE = InnoDB;

CREATE TABLE episode_comment (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    episode_id        BIGINT       NOT NULL,
    member_id         BIGINT       NOT NULL,
    content           VARCHAR(500) NOT NULL,
    moderation_status VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING, APPROVED, BLOCKED, NEEDS_REVIEW',
    moderation_reason VARCHAR(200) NULL,
    created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_comment_episode (episode_id, id),
    -- 판별 대기 댓글을 오래된 순으로 가져온다
    KEY idx_comment_moderation (moderation_status, id)
) ENGINE = InnoDB;

CREATE TABLE notification (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    member_id  BIGINT      NOT NULL,
    episode_id BIGINT      NOT NULL,
    type       VARCHAR(30) NOT NULL COMMENT 'NEW_EPISODE',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    read_at    DATETIME(6) NULL,
    PRIMARY KEY (id),
    -- 같은 알림을 두 번 넣지 못하게 하는 근거
    UNIQUE KEY uk_notification_member_episode_type (member_id, episode_id, type)
) ENGINE = InnoDB;

CREATE TABLE outbox_event (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    event_type   VARCHAR(50) NOT NULL,
    aggregate_id BIGINT      NOT NULL,
    payload      JSON        NOT NULL,
    created_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    published_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    -- 릴레이: published_at IS NULL 인 행을 id 순으로 가져온다
    KEY idx_outbox_unpublished (published_at, id)
) ENGINE = InnoDB;
