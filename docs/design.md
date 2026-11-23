# 전체 설계 문서

> 작성: 2026-11-23 · 상태: 초안 (사용자 검토 전)
> 이 문서는 구현 전에 방향을 맞추기 위한 것이다. 여기서 "제안"이라고 적은 항목은 확정이 아니며, 확정되면 `docs/adr/`에 ADR로 옮긴다.
> 성능 수치는 이 문서에 하나도 없다. 수치는 측정한 뒤 `docs/problems/`에만 적는다.

## 1. 목적과 성공 기준

가상의 연재형 콘텐츠 플랫폼 백엔드를 만들고, 세 가지 핵심 문제를 **측정 → 개선 → 재측정**한 기록을 남긴다. 결과물은 지원서와 면접에서 "왜 이렇게 설계했고, 내부에서 무슨 일이 일어나는가"를 설명하는 근거로 쓴다.

성공 기준은 다음과 같다.

1. 핵심 문제 3개 각각에 대해 `docs/problems/`에 개선 전후 실측값과 측정 조건이 있다.
2. 각 문제에서 대안을 2개 이상 실제로 구현해 비교했다. 말로만 비교하지 않는다.
3. 장애 주입 3건 이상에 대해 가설, 관측, 조치, 회고가 `docs/incidents/`에 있다.
4. 11/29까지 NCP 리소스를 전부 반납했고 크레딧 초과 청구가 없다.
5. 저장소만 보고 제3자가 로컬에서 실행하고 테스트를 돌릴 수 있다.

## 2. 범위

### 만드는 것

| 구분 | 항목 |
|---|---|
| 핵심 | 정시 공개 트래픽(캐시 동시 만료), 조회수·좋아요 집계, 유료 회차 구매 |
| 확장 | Kafka 새 회차 알림, LLM 댓글 판별, 분위기 검색, Terraform |
| 공통 | 모니터링, 부하 테스트, 장애 주입 |

### 만들지 않는 것

- **실제 인증**: 로그인, 토큰 발급은 만들지 않는다. 요청 헤더 `X-Member-Id`를 회원 식별자로 믿는다. 부하 테스트에서 인증 비용이 측정값에 섞이지 않게 하려는 선택이고, 한계로 기록한다.
- **실제 결제**: 외부 결제사 연동은 없다. 구매는 서비스 내부 코인 차감이다.
- **실제 푸시 발송**: 알림은 `notification` 테이블 적재와 가짜 발송기 호출까지만 한다.
- **화면**: API만 만든다.
- **실제 브랜드와 작품 데이터**: 전부 가상 데이터다.

## 3. 전체 구조

### 3.1 애플리케이션 형태 (제안)

**모듈러 모놀리스** 하나를 실행 프로필로 나눠 띄운다.

- `api` 프로필: HTTP 요청 처리
- `worker` 프로필: Kafka 소비, outbox 릴레이, Spring Batch 작업

서비스를 여러 개로 쪼개지 않는 이유는 일주일 안에 핵심 3개를 깊게 파는 것이 목표이기 때문이다. 대신 패키지를 도메인별로 나누고 도메인 사이 참조 방향을 정해 둔다. 1차 구현 뒤 이 경계를 정리하는 작업을 리팩터링 PR 후보로 둔다.

패키지 구성은 다음과 같다.

| 패키지 | 책임 |
|---|---|
| `catalog` | 작품, 회차, 공개 일정, 목록·상세 조회 |
| `member` | 회원, 구독 |
| `purchase` | 지갑, 구매, 멱등키 |
| `engagement` | 조회수, 좋아요, 순위 |
| `comment` | 댓글, 판별 상태 |
| `notification` | outbox, 알림 분배와 발송 |
| `search` | 임베딩, 분위기 검색 |
| `common` | 캐시, 데이터소스 라우팅, 외부 API 클라이언트, 공통 예외 |

### 3.2 구성도

```mermaid
flowchart LR
  client["k6 / 클라이언트"] --> nginx

  subgraph EDGE["edge-1"]
    nginx["nginx"]
    obs["Prometheus · Grafana · Loki"]
  end

  subgraph APP["app-1 (부하 테스트 때 app-2, app-3 추가)"]
    api["api 프로필"]
    worker["worker 프로필"]
  end

  subgraph DB1["db-1"]
    mysqlp[("MySQL 원본")]
  end

  subgraph DB2["db-2"]
    mysqlr[("MySQL 복제본")]
  end

  subgraph MID["mid-1"]
    redis[("Redis")]
    kafka[["Kafka (단일 브로커)"]]
    pg[("PostgreSQL + pgvector")]
  end

  nginx --> api
  api --> redis
  api -->|쓰기| mysqlp
  api -->|읽기| mysqlr
  api --> pg
  api --> kafka
  kafka --> worker
  worker --> mysqlp
  worker --> redis
  worker --> clova["CLOVA Studio API"]
  mysqlp -. 비동기 복제 .-> mysqlr
  obs -. "지표·로그 수집" .-> api
```

### 3.3 요청 흐름 요약

- **읽기**: nginx → api → Redis 캐시 → (없으면) MySQL 복제본
- **쓰기**: nginx → api → MySQL 원본. 이벤트가 필요한 쓰기는 같은 트랜잭션에서 outbox에 기록한다.
- **비동기**: worker가 outbox를 Kafka로 내보내고, Kafka 소비자가 알림 분배, 댓글 판별을 처리한다.
- **배치**: worker의 Spring Batch가 Redis에 쌓인 조회수를 MySQL에 반영한다.

## 4. 데이터 모델

### 4.1 MySQL 테이블 (초안)

```mermaid
erDiagram
  member ||--o{ subscription : "구독"
  series ||--o{ subscription : "구독됨"
  series ||--o{ episode : "포함"
  member ||--|| wallet : "보유"
  member ||--o{ wallet_ledger : "거래"
  member ||--o{ purchase : "구매"
  episode ||--o{ purchase : "판매"
  episode ||--|| episode_stat : "집계"
  member ||--o{ episode_like : "좋아요"
  episode ||--o{ episode_like : "받음"
  episode ||--o{ comment : "달림"
  member ||--o{ comment : "작성"
  member ||--o{ notification : "수신"
  episode ||--o{ notification : "대상"
```

| 테이블 | 주요 컬럼 | 키·제약 | 메모 |
|---|---|---|---|
| `member` | id, nickname, created_at | PK(id) | 100만 건 |
| `series` | id, title, author_name, genre, synopsis, publish_day, status | PK(id) | 1천 건 |
| `episode` | id, series_id, episode_no, title, price, publish_at | PK(id), UNIQUE(series_id, episode_no), INDEX(publish_at) | 10만 건. price가 0이면 무료 |
| `subscription` | member_id, series_id, created_at | PK(series_id, member_id), INDEX(member_id) | 알림 분배가 작품 기준으로 훑으므로 series_id를 앞에 둔다 |
| `wallet` | member_id, balance, version | PK(member_id) | 락 방식 비교 대상 |
| `wallet_ledger` | id, member_id, amount, reason, purchase_id, created_at | PK(id), INDEX(member_id) | 잔액 검증의 근거 |
| `purchase` | id, member_id, episode_id, price, created_at | PK(id), UNIQUE(member_id, episode_id) | 같은 회차 중복 구매의 마지막 방어선 |
| `idempotency_record` | idempotency_key, member_id, request_hash, status, response_body, created_at | PK(member_id, idempotency_key) | 재시도 요청에 같은 응답을 돌려준다 |
| `episode_stat` | episode_id, view_count, like_count, updated_at | PK(episode_id) | 자주 바뀌는 숫자를 `episode`에서 분리한다 |
| `episode_view_bucket` | bucket_start, episode_id, view_count | PK(bucket_start, episode_id) | 배치 반영의 멱등성 근거 |
| `episode_like` | member_id, episode_id, created_at | PK(episode_id, member_id) | 좋아요의 원본 |
| `comment` | id, episode_id, member_id, content, moderation_status, moderation_reason, created_at | PK(id), INDEX(episode_id, id) | 상태: PENDING, APPROVED, BLOCKED, NEEDS_REVIEW |
| `notification` | id, member_id, episode_id, type, created_at | PK(id), UNIQUE(member_id, episode_id, type) | 중복 발송 방지 근거 |
| `outbox_event` | id, event_type, aggregate_id, payload, created_at, published_at | PK(id), INDEX(published_at, id) | 트랜잭션 아웃박스 |

### 4.2 PostgreSQL (pgvector)

| 테이블 | 주요 컬럼 | 메모 |
|---|---|---|
| `series_embedding` | series_id, embedding vector(1024), search_text | CLOVA Studio 임베딩 v2의 응답 차원이 1,024다 |

MySQL과 PostgreSQL을 함께 쓰는 이유는 벡터 검색 때문이다. 검색 색인은 원본이 아니고 MySQL에서 다시 만들 수 있는 파생 데이터로 다룬다.

### 4.3 더미 데이터

| 대상 | 규모 | 생성 방식 |
|---|---|---|
| 작품 | 1천 | 제목·소개는 CLOVA Studio로 생성, 나머지는 스크립트 |
| 회차 | 10만 | 스크립트 (작품당 평균 100화, 공개 요일·시각 포함) |
| 회원 | 100만 | 스크립트 |
| 구독 | 수백만 | 스크립트. 인기 작품에 몰리도록 편중 분포를 준다. 상위 작품은 구독자 수십만 명 |
| 지갑 | 100만 | 스크립트 |
| 댓글 | 씨앗 수천 개 | CLOVA Studio로 정상·광고·욕설·스포일러 유형을 생성하고, 스크립트로 조합해 늘린다 |

- 생성기는 `tools/datagen/`에 두고 난수 씨앗을 고정해 같은 데이터를 다시 만들 수 있게 한다.
- 대량 적재는 CSV 파일과 `LOAD DATA`를 쓴다.
- 구독이 편중되어야 "구독자 수십만 명 알림"과 "인기 회차에 요청 집중"을 재현할 수 있다.

## 5. API 개요

| 메서드 | 경로 | 설명 | 관련 문제 |
|---|---|---|---|
| GET | `/series` | 작품 목록 (요일·장르 필터) | 정시 공개 |
| GET | `/series/{id}` | 작품 상세 | 정시 공개 |
| GET | `/series/{id}/episodes` | 회차 목록 | 정시 공개 |
| GET | `/updates/today` | 오늘 공개된 회차 | 정시 공개 |
| GET | `/episodes/{id}` | 회차 본문. 조회수 1 증가, 유료면 구매 여부 확인 | 정시 공개, 집계 |
| POST | `/episodes/{id}/like`, DELETE 동일 | 좋아요, 취소 | 집계 |
| GET | `/rankings/realtime` | 실시간 인기 순위 | 집계 |
| POST | `/episodes/{id}/purchase` | 구매. `Idempotency-Key` 헤더 필수 | 구매 |
| GET | `/members/me/wallet` | 잔액 | 구매 |
| POST | `/series/{id}/subscription`, DELETE 동일 | 구독, 해지 | 알림 |
| GET | `/members/me/notifications` | 알림 목록 | 알림 |
| GET, POST | `/episodes/{id}/comments` | 댓글 목록, 작성 | 댓글 판별 |
| GET | `/search/mood?q=` | 분위기 검색 | 분위기 검색 |
| POST | `/admin/episodes` | 회차 등록 (공개 시각 예약) | 알림 |

## 6. 핵심 문제 설계

세 문제 모두 같은 순서로 진행한다. **무방비 상태를 먼저 만들고 측정한 뒤** 대안을 하나씩 올린다. 처음부터 좋은 구현을 넣으면 개선 전 수치가 없어 비교할 수 없다.

### 6.1 정시 공개 트래픽

**문제**: 회차는 정해진 시각에 한꺼번에 공개된다. 그 시각에 목록·상세 캐시가 동시에 만료되거나 무효화되면, 캐시에 없는 같은 키를 수많은 요청이 동시에 DB에서 읽으려 한다.

함께 다뤄야 하는 문제가 하나 더 있다. 공개 시각 직전에 만들어진 캐시가 공개 시각을 넘겨 살아 있으면 새 회차가 한동안 보이지 않는다.

**기준선**: 고정 TTL의 Redis 캐시, 보호 장치 없음.

**비교할 대안**

| 대안 | 막는 것 | 막지 못하는 것 |
|---|---|---|
| TTL에 무작위 편차 추가 | 여러 키의 동시 만료 | 인기 키 하나에 몰리는 요청 |
| 캐시 미스 때 분산 락 (한 요청만 DB 조회) | 인기 키 하나에 몰리는 요청 | 락 대기 지연, 락 보유자 장애 |
| 확률적 조기 갱신 | 만료 순간의 몰림 | 요청이 드문 키에는 효과 없음 |
| 논리적 만료 + 오래된 값 반환 | 응답 지연 | 잠깐의 오래된 데이터 |
| 공개 시각 직전 사전 적재 | 공개 순간의 미스 자체 | 예정에 없던 무효화 |
| 인스턴스 내 캐시 + 요청 합치기 | Redis 왕복, 같은 인스턴스 내 중복 조회 | 인스턴스 간 불일치 |

공개 시각은 미리 알 수 있는 값이므로 **사전 적재**가 이 도메인에 가장 맞는 답이라는 가설을 세운다. 사전 적재만으로 부족한 경우(예: 운영 중 캐시 삭제)에 대비해 락이나 조기 갱신을 한 겹 더 둔다.

**측정 항목**: 공개 시각 전후의 DB 초당 쿼리 수, 커넥션 풀 대기, 응답 시간 p95·p99, 오류율, 캐시 적중률, 새 회차가 실제로 보이기까지 걸린 시간.

**깊이 팔 내부 동작**: Redis 키 만료 방식(접근 시 삭제와 주기적 표본 삭제), 단일 스레드 명령 처리, `SET NX PX`와 Lua로 락을 안전하게 푸는 이유, Lettuce와 Redisson의 락 구현 차이.

### 6.2 조회수·좋아요 집계

**문제**: 조회 요청마다 `UPDATE ... SET view_count = view_count + 1`을 하면 인기 회차의 한 행에 쓰기가 몰려 행 락 대기가 생기고, 읽기 요청이 원본 DB 쓰기를 유발한다.

조회수와 좋아요는 요구하는 정합성이 다르므로 다르게 설계한다.

| 대상 | 요구 수준 | 제안 |
|---|---|---|
| 조회수 | 근사치 허용, 약간의 유실 허용 | Redis에 쌓고 Spring Batch로 주기 반영 |
| 좋아요 여부 | 회원 단위로 정확해야 함 | `episode_like` 행이 원본 |
| 좋아요 수 | 잠깐 어긋나도 됨 | Redis 카운터 + 배치로 원본과 대조 보정 |
| 실시간 순위 | 근사치 허용 | Redis 정렬 집합 |

**조회수 반영 방식 대안**

| 대안 | 장점 | 단점 |
|---|---|---|
| 요청마다 DB 갱신 (기준선) | 항상 정확 | 인기 행 락 경합, 원본 부하 |
| Redis 증가 + 주기 반영 | 빠름, 구현 단순 | Redis 장애 시 미반영분 유실 |
| Kafka에 조회 이벤트 적재 후 집계 | 유실에 강함, 재처리 가능 | 구성과 운영이 무거움 |
| 인스턴스 메모리에 모았다가 반영 | 가장 빠름 | 인스턴스 종료 시 유실, 인스턴스마다 따로 논다 |

**배치 반영의 멱등성 (제안)**: 조회수를 분 단위 버킷 해시(`views:{분}` → 회차별 증가량)에 쌓는다. 배치는 이미 닫힌 버킷만 읽어 `episode_view_bucket`에 (버킷, 회차) 단위로 기록하고 `episode_stat`에 더한다. 배치가 중간에 실패해 다시 돌아도 같은 버킷이 두 번 더해지지 않는다.

**측정 항목**: 처리량, 응답 시간 p95·p99, InnoDB 행 락 대기, 테스트 종료 후 기대 조회수와 실제 조회수의 차이, Redis를 강제 종료했을 때의 유실량.

**깊이 팔 내부 동작**: InnoDB 행 락과 갱신 경합, Redis 영속화(RDB, AOF `everysec`)와 유실 구간, Spring Batch의 청크 처리·재시작·JobRepository, HyperLogLog의 오차.

### 6.3 유료 회차 구매

**문제**: 동시 요청에서 세 가지가 깨질 수 있다.

1. 같은 요청이 두 번 처리된다 (연속 클릭, 클라이언트 재시도).
2. 같은 회원의 서로 다른 구매가 동시에 잔액을 읽어 잔액이 음수가 되거나 차감이 누락된다.
3. 같은 회차를 두 번 구매한다.

**방어를 겹으로 둔다**

| 겹 | 수단 | 막는 것 |
|---|---|---|
| 1 | 멱등키 (`Idempotency-Key` + 요청 해시 + 저장된 응답) | 같은 요청의 재처리. 재시도에는 처음과 같은 응답을 돌려준다 |
| 2 | 지갑 동시성 제어 (아래 비교) | 잔액 갱신 누락, 음수 잔액 |
| 3 | `purchase`의 UNIQUE(member_id, episode_id) | 같은 회차 중복 구매. 앞의 두 겹이 뚫려도 DB가 막는다 |

**지갑 동시성 제어 대안**

| 대안 | 방식 | 예상되는 약점 |
|---|---|---|
| 제어 없음 (기준선) | 읽고 계산해서 쓴다 | 갱신 누락 재현용 |
| 비관적 락 | `SELECT ... FOR UPDATE` | 락 대기, 데드락 가능성, 커넥션 점유 |
| 낙관적 락 | `version` 컬럼, 충돌 시 재시도 | 경합이 심하면 재시도 폭증 |
| 조건부 원자 갱신 | `UPDATE wallet SET balance = balance - ? WHERE member_id = ? AND balance >= ?` | 복잡한 검증 로직을 넣기 어렵다 |
| Redis 분산 락 | DB 밖에서 직렬화 | 락 만료와 트랜잭션 커밋 순서 문제 |

경합 양상을 둘로 나눠 측정한다. 한 회원에게 동시 요청이 몰리는 경우와, 서로 다른 회원 다수가 동시에 구매하는 경우는 결과가 다르게 나올 것이다.

**측정 항목**: 정확성 검증(음수 잔액 0건, 중복 구매 0건, 거래 내역 합계와 잔액 일치), 처리량, 응답 시간 p95·p99, 데드락 수, 재시도 수.

**읽기 복제본과의 관계**: 구매 직후 "이 회차를 볼 수 있는가"를 복제본에서 읽으면 복제 지연 때문에 방금 산 회차가 안 보일 수 있다. 구매 여부 확인은 원본에서 읽거나 구매 시점에 캐시에 써 둔다. 이 판단을 ADR로 남긴다.

**깊이 팔 내부 동작**: InnoDB의 레코드 락·갭 락·넥스트 키 락, REPEATABLE READ와 MVCC, 유니크 인덱스 중복 검사 때 걸리는 락과 동시 삽입 데드락, JPA `@Version`의 동작.

## 7. 확장 항목 설계

### 7.1 Kafka 새 회차 알림

```mermaid
flowchart LR
  A["회차 공개"] -->|같은 트랜잭션| B["outbox_event"]
  B --> C["릴레이"]
  C --> D[["episode.published"]]
  D --> E["분배 소비자"]
  E -->|구독자 범위 단위로 쪼갬| F[["notification.send"]]
  F --> G["발송 소비자"]
  G --> H["notification 적재 + 가짜 발송"]
  G -->|재시도 초과| I[["notification.send.dlq"]]
```

- **이벤트 유실 방지**: 회차 공개와 이벤트 기록을 한 트랜잭션에 묶는다(트랜잭션 아웃박스). DB 커밋 후 Kafka 전송이 실패해도 릴레이가 다시 보낸다.
- **대량 분배**: 구독자 수십만 명을 한 메시지로 처리하지 않는다. 구독자를 `member_id` 범위로 나눠 여러 메시지로 만든다. 실패하면 해당 범위만 다시 처리한다.
- **중복 발송 방지**: Kafka는 적어도 한 번 전달을 전제로 쓰고, 발송 소비자가 `notification`의 UNIQUE(member_id, episode_id, type)으로 중복을 걸러낸다.
- **재시도와 DLQ**: 일시 오류는 간격을 늘려 가며 재시도하고, 횟수를 넘기면 DLQ로 보낸다. DLQ 메시지를 다시 넣는 절차까지 만든다.
- **한계**: 브로커가 한 대라 브로커 장애 복구는 보여 주지 못한다. 장애 주입은 소비 지연으로 한다.
- **비교 대상**: RabbitMQ(큐 방식, 메시지 단위 확인 응답)와 Kafka(로그 방식, 오프셋, 재처리)의 차이. 프로듀서 멱등성·트랜잭션만으로 부족하고 소비자 멱등성이 필요한 이유.

### 7.2 LLM 댓글 판별

CLOVA Studio의 호출 한도가 설계를 결정한다. 문서 기준(2025-07-17) 한도는 테스트 앱에서 HCX-DASH-002가 분당 90건, HCX-007이 분당 60건이다. 댓글 작성 요청 안에서 LLM을 직접 부르면 한도와 지연이 그대로 사용자 응답에 반영되므로 **비동기로 분리한다.**

- **흐름**: 댓글 작성 → 금칙어 규칙으로 1차 검사 → `PENDING`으로 저장하고 즉시 응답 → `comment.created` 이벤트 → 판별 소비자가 CLOVA Studio 호출 → 상태 갱신
- **외부 API 격리**: 타임아웃, 간격을 늘리는 재시도, 서킷 브레이커, 호출 한도에 맞춘 속도 제한을 둔다(Resilience4j 제안).
- **실패 시**: 댓글은 `PENDING`으로 남고 나중에 다시 판별한다. 서비스는 멈추지 않는다.
- **호출 수 절약**: 댓글 여러 개를 한 번의 호출로 묶어 판별한다.
- **모델 선택 (미확정)**: HCX-007만 JSON 스키마 고정 출력을 지원한다. HCX-DASH-002는 더 가벼운 모델이지만 출력 형식을 직접 검증해야 한다. 단가를 확인한 뒤 정한다.
- **부하 테스트와 장애 주입**: 실제 API를 부르지 않고 지연과 실패를 조절할 수 있는 가짜 서버를 쓴다.
- **결정할 것**: `PENDING` 댓글을 다른 사람에게 보여 줄지(먼저 게시하고 나중에 내림) 숨길지(판별 후 게시).

### 7.3 분위기 검색

- 작품 소개를 CLOVA Studio 임베딩 v2로 벡터화해 pgvector에 넣고, 검색어도 벡터화해 가까운 작품을 찾는다.
- 키워드 검색 결과와 벡터 검색 결과를 순위 기반으로 합친다(RRF 제안).
- **알아 둘 점**: 작품이 1천 개면 인덱스 없이 전부 비교해도 충분히 빠를 것이다. HNSW와 IVFFlat 비교는 이 규모에서는 의미가 없으므로 회차 단위 10만 건 또는 합성 벡터로 따로 실험하고, 합성 데이터임을 기록에 명시한다.
- **위험**: 임베딩 v2 테스트 앱 한도가 분당 4만 토큰이라 10만 건 임베딩은 오래 걸린다. 일정이 밀리면 가장 먼저 줄이는 항목이다.

### 7.4 Terraform

- 프로바이더: `NaverCloudPlatform/ncloud` (2026-07 기준 최신 4.0.7), VPC 환경 전용.
- 관리 대상: VPC, 서브넷, ACG와 규칙, 로그인 키, 서버, 공인 IP, 초기화 스크립트.
- 부하 테스트용 증설은 변수(`app_count`, `enable_loadgen`)로 켜고 끈다.
- 상태 파일은 로컬에 두고 git에서 제외한다. 일주일짜리 1인 환경이라 원격 상태 저장소는 두지 않는다.
- 액세스 키는 환경 변수 `NCLOUD_ACCESS_KEY`, `NCLOUD_SECRET_KEY`로만 넣는다.

## 8. 인프라

### 8.1 서버 구성 (제안)

관리형 DB, 로드밸런서, NAT Gateway가 크레딧 적용 대상인지 확인되지 않았다. 확인된 것은 Server뿐이므로 **전부 서버에 Docker Compose로 직접 설치**하는 것을 기본으로 한다.

| 서버 | 사양 (제안) | 역할 | 기간 |
|---|---|---|---|
| `edge-1` | 2 vCPU / 8 GB | nginx, Prometheus, Grafana, Loki, 배포 실행기 | 상시 |
| `app-1` | 2 vCPU / 8 GB | api, worker | 상시 |
| `db-1` | 4 vCPU / 16 GB | MySQL 원본 | 상시 |
| `db-2` | 2 vCPU / 8 GB | MySQL 복제본 | 상시 |
| `mid-1` | 2 vCPU / 8 GB | Redis, Kafka, PostgreSQL | 상시 |
| `app-2`, `app-3` | 2 vCPU / 8 GB | api 증설 | 5~6일차 |
| `load-1` | 4 vCPU급 | k6 부하 발생기 | 5~6일차 |

- MySQL 원본을 혼자 두는 이유는 핵심 문제 2, 3의 병목을 볼 때 다른 프로세스의 간섭을 빼기 위해서다.
- 부하 발생기는 측정 대상과 다른 서버에 둔다.

### 8.2 네트워크 (제안)

- VPC 하나, 공개 서브넷 하나에 모든 서버를 둔다.
- 서버마다 공인 IP를 붙이고 ACG로 막는다. 외부에서 들어오는 것은 `edge-1`의 80·443과 사용자 IP에서 오는 22뿐이다. 나머지 포트는 VPC 내부 대역에서만 받는다.
- 운영 환경이라면 DB를 사설 서브넷에 두고 NAT Gateway를 쓰는 것이 맞다. 여기서는 NAT Gateway의 크레딧 적용 여부를 모르고 일주일짜리 환경이라 이렇게 한다. 이 타협을 ADR에 남긴다.

### 8.3 배포 (제안)

- **CI**: GitHub Actions에서 빌드, 테스트, 이미지 생성 후 GHCR에 올린다.
- **CD**: `edge-1`에 자체 실행기를 두고 `main` 반영 시 각 서버에서 이미지를 받아 다시 띄운다. 외부에서 서버로 들어오는 SSH를 열지 않아도 된다.
- **주의**: 저장소가 공개라면 자체 실행기는 외부 PR이 서버에서 코드를 실행하는 통로가 될 수 있다. 배포 작업은 `main` 반영과 수동 실행에만 반응하게 제한한다.

### 8.4 예산 (추정, 단가 미확인)

공식 요금 페이지는 숫자를 읽지 못했다. 아래 단가는 리셀러 페이지의 **이전 세대(g2) 요금**이며 검증되지 않았다. 콘솔 요금 계산기에서 실제 단가를 확인한 뒤 이 표를 다시 계산한다.

| 항목 | 계산 | 추정 금액 |
|---|---|---|
| 상시 서버 5대 | (123원 × 4 + 245원) × 144시간 (6일) | 약 106,000원 |
| 증설 서버 3대 | (123원 × 2 + 245원) × 10시간 × 2일 | 약 10,000원 |
| 공인 IP, 추가 디스크 | 단가 미확인, 예비 | 10,000원 |
| CLOVA Studio | 단가 미확인, 상한으로 관리 | 30,000원 |
| **합계** | | **약 156,000원** |
| 여유 | 200,000원 - 합계 | 약 44,000원 |

- 가정 단가: 2 vCPU / 8 GB 시간당 123원, 4 vCPU / 16 GB 시간당 245원.
- 부가세가 크레딧에서 어떻게 차감되는지 확인하지 못했다. 표시 요금에 10%가 더 붙는다면 여유가 줄어든다.
- 서버를 정지해도 기본 디스크 요금은 청구된다. 쓰지 않는 서버는 정지가 아니라 반납한다.
- 콘솔에서 예산 알림을 15만 원과 18만 원에 걸어 둔다.

### 8.5 작업 환경의 제약

- Claude Code 클라우드 세션에서는 `ncloud.com` 접속이 막혀 있다. NCP API 호출도 막혀 있을 가능성이 높다.
- 따라서 `terraform apply`와 서버 접속은 사용자가 자기 PC에서 실행하는 것을 기본으로 한다. 세션에서 직접 실행하려면 클라우드 환경의 네트워크 허용 목록에 NCP API 호스트를 추가해야 한다.
- 세션 안에서는 코드 작성, 로컬 Docker 기반 테스트, Terraform 코드 작성과 문법 검증까지 한다.

## 9. 관측

| 대상 | 수집 수단 | 꼭 볼 지표 |
|---|---|---|
| 애플리케이션 | Micrometer → Prometheus | 요청 수, 응답 시간 분포, 오류율, 커넥션 풀 대기, 캐시 적중률, 서킷 브레이커 상태 |
| MySQL | mysqld_exporter | 초당 쿼리 수, 행 락 대기, 데드락, 복제 지연 |
| Redis | redis_exporter | 명령 처리량, 메모리, 키 만료·축출 수 |
| Kafka | kafka exporter | 소비 지연, 토픽별 유입량, DLQ 적재량 |
| 서버 | node_exporter | CPU, 메모리, 디스크, 네트워크 |
| 로그 | Loki | 요청 식별자로 묶은 오류 로그 |
| 부하 테스트 | k6 → Prometheus | 가상 사용자 수, 요청률, 응답 시간 |

부하 테스트 결과와 서버 지표를 같은 Grafana 시간축에서 본다. 그래프는 이미지로 내보내 `docs/problems/`에 붙인다.

## 10. 부하 테스트

- **도구 (제안)**: k6. 시나리오를 코드로 저장소에 남길 수 있고, 발생기 한 대로 충분하며, 결과를 Prometheus로 바로 보낼 수 있다. nGrinder는 컨트롤러와 에이전트를 따로 띄워야 해서 일주일 일정에는 무겁다.
- **절차**: 먼저 단계적으로 부하를 올려 한계 지점을 찾고, 그 지점 근처에서 개선 전후를 같은 조건으로 비교한다.

| 시나리오 | 내용 | 대상 문제 |
|---|---|---|
| 정시 공개 | 평소 부하를 유지하다 공개 시각에 요청이 급증한다. 방금 공개된 회차와 목록에 요청이 몰린다 | 6.1 |
| 조회 집중 | 인기 회차 소수에 조회와 좋아요가 편중된다 | 6.2 |
| 동일 회원 동시 구매 | 한 회원이 같은 회차 또는 여러 회차를 동시에 구매한다 | 6.3 |
| 다수 회원 동시 구매 | 많은 회원이 같은 회차를 동시에 구매한다 | 6.3 |
| 혼합 | 읽기 위주에 쓰기가 섞인 일반 부하 | 전체, 장애 주입의 배경 부하 |

모든 측정 기록에 서버 사양, 인스턴스 수, 데이터 규모, 시나리오 설정, 실행 시각, 커밋 해시를 적는다.

## 11. 장애 주입 (6일차)

| 주입 | 가설 | 확인할 것 |
|---|---|---|
| Redis 중지 | 캐시 조회 실패가 DB 조회로 넘어가고, 조회수는 그 구간만 유실된다 | 응답 시간 변화, DB 부하, 유실량, 복구 후 정상화 시간 |
| Kafka 소비 지연 | 알림이 늦어질 뿐 유실이나 중복은 없다 | 소비 지연 추이, 따라잡는 시간, 중복 알림 0건 |
| LLM 응답 지연 | 서킷이 열리고 댓글 작성은 영향받지 않는다 | 댓글 작성 응답 시간, `PENDING` 적체와 해소 |
| MySQL 복제본 중지 (여유 시) | 읽기가 원본으로 넘어간다 | 전환 시간, 원본 부하 |

각 건은 `docs/incidents/`에 가설 → 주입 방법 → 관측 → 원인 → 조치 → 남은 한계 순으로 기록한다.

## 12. 테스트 전략

| 종류 | 도구 | 대상 |
|---|---|---|
| 단위 테스트 | JUnit 5 | 도메인 규칙 (공개 여부 판정, 잔액 계산, 버킷 계산) |
| 통합 테스트 | Testcontainers (MySQL, Redis, Kafka) | 저장소, 캐시, 메시지 소비, 배치 |
| 동시성 테스트 | 스레드 풀 + 동시 시작 장치 | 구매 중복, 잔액 정확성, 좋아요 토글 |
| 외부 API 테스트 | 가짜 서버 | 타임아웃, 재시도, 서킷 브레이커 |

락 방식 비교는 가짜 DB가 아니라 실제 MySQL 컨테이너에서 한다. H2는 InnoDB의 락 동작을 재현하지 못한다.

## 13. 저장소 구조와 작업 방식

```
webtoon-backend-lab/
├─ CLAUDE.md
├─ README.md
├─ app/                  Spring Boot 애플리케이션
├─ infra/
│  ├─ terraform/         NCP 리소스
│  ├─ compose/           서버 역할별 Docker Compose
│  └─ monitoring/        Prometheus, Grafana, Loki 설정
├─ loadtest/             k6 시나리오
├─ tools/datagen/        더미 데이터 생성기
├─ docs/
│  ├─ design.md          이 문서
│  ├─ adr/               설계 결정
│  ├─ problems/          문제별 측정 기록
│  ├─ incidents/         장애 주입 회고
│  ├─ notes/             기술별 한 장 메모
│  └─ ai-log.md          AI 활용 기록
└─ .github/workflows/
```

- 작업 단위마다 브랜치와 PR을 만들고, PR 본문에 영향 범위와 테스트 방법을 적는다.
- 언어·프레임워크 버전(제안): Java 21, Spring Boot 최신 안정 버전, Gradle. 프로젝트를 생성할 때 확정한다.

### ADR

확정된 것: [0001 주 DB는 MySQL, 벡터 검색만 PostgreSQL로 분리](adr/0001-mysql-postgresql-분리.md)

아래는 후보다. 번호는 확정되는 순서대로 붙인다.

- 모듈러 모놀리스와 실행 프로필 분리
- 공개 서브넷 + ACG 구성
- 데이터 저장소를 서버에 직접 설치
- 인증 생략과 `X-Member-Id`
- 캐시 동시 만료 대응 방식
- 조회수 집계와 배치 반영 방식
- 구매 동시성 제어 방식
- 알림 전달 보장 (아웃박스, 멱등 소비, DLQ)
- 외부 LLM 호출 격리
- 벡터 인덱스 선택
- 부하 테스트 도구
- 배포 방식

### 기술 메모 목록 (`docs/notes/`)

Redis, MySQL InnoDB 락과 격리 수준, MySQL 복제, Spring Batch, Kafka, pgvector, Resilience4j, Terraform, k6.

## 14. 일정

크레딧 만료일은 11/30이다. 만료 시각을 모르므로 **11/29 밤까지 전부 반납**하는 기존 계획을 유지하고, 11/30 오전에 콘솔에서 남은 리소스와 청구 내역을 확인한다.

| 일차 | 날짜 | 할 일 | 끝났다고 볼 기준 |
|---|---|---|---|
| 1 | 11/23 (월) | 프로젝트 생성, 테이블 설계, Terraform 코드, 더미 데이터 생성기 | 로컬 Compose에서 앱이 뜨고 테이블이 만들어진다. 서버가 떠 있다 |
| 2 | 11/24 (화) | 목록·회차 API, 캐시(기준선), 복제본 라우팅, 구매(기준선과 대안) | 구매 동시성 테스트가 대안별로 돌아간다 |
| 3 | 11/25 (수) | 조회수 집계(기준선과 Redis + 배치), 알림(아웃박스, 분배, DLQ) | 배치 재실행에도 조회수가 두 번 더해지지 않는다 |
| 4 | 11/26 (목) | 캐시 대안 구현, 댓글 판별, 임베딩과 분위기 검색 | 핵심 3개의 대안이 설정으로 전환된다 |
| 5 | 11/27 (금) | 증설, 부하 테스트, 핵심 3개 전후 측정 | `docs/problems/` 3건에 실측값이 있다 |
| 6 | 11/28 (토) | 장애 주입, 모니터링 정리, 회고, 부족한 측정 보충 | `docs/incidents/` 3건 |
| 7 | 11/29 (일) | 백업, 홈서버 축소 이전, `terraform destroy`, 콘솔 확인 | 콘솔에 과금 리소스가 0개 |
| 이후 | ~12/06 | README, 구성도, 성능 그래프, 기술 메모 정리, 라이브 코딩 연습 | 지원서 제출 |

핵심 3개의 대안은 설정값으로 전환할 수 있게 만든다. 그래야 5일차에 같은 배포본으로 전후를 번갈아 측정할 수 있다.

## 15. 위험과 대응

| 위험 | 영향 | 대응 |
|---|---|---|
| 서버·CLOVA Studio 단가가 추정과 다르다 | 크레딧 초과 청구 | 서버 생성 전에 요금 계산기로 확인, 예산 알림 설정 |
| 크레딧 미적용 상품을 실수로 만든다 | 실제 청구 | Terraform에 Server 계열 리소스만 둔다. 새 상품은 적용 여부 확인 후 추가 |
| 평일 작업 시간 부족 | 확장 항목 미완 | 정해 둔 순서대로 줄인다. 핵심 3개의 측정은 지킨다 |
| CLOVA Studio 호출 한도가 낮다 | 더미 데이터와 임베딩 생성 지연 | 1일차에 생성을 시작해 백그라운드로 돌린다. 서비스 앱 전환 가능 여부 확인 |
| 한 서버에 여러 저장소를 같이 둔다 | 측정값 간섭 | MySQL 원본은 단독 서버. 간섭이 보이면 여유 예산으로 분리 |
| 세션에서 NCP에 접근하지 못한다 | 인프라 작업을 Claude가 직접 못 한다 | 사용자가 로컬에서 실행하거나 허용 목록에 추가 |
| 7일차 반납 누락 | 만료 후 청구 | `terraform destroy` 후 콘솔에서 서버, 디스크, 공인 IP, 이미지를 직접 확인 |

## 16. 사용자가 정하거나 확인할 것

1. 콘솔 요금 계산기의 서버 단가 (Standard-g3 2 vCPU / 8 GB, 4 vCPU / 16 GB), 공인 IP와 추가 디스크 단가
2. CLOVA Studio 모델별 단가와 임베딩 단가, 서비스 앱 전환 가능 여부
3. 서버 구성 5대 안에 동의하는지
4. 공개 서브넷 + ACG 구성에 동의하는지
5. 부하 테스트 도구를 k6로 할지
6. 저장소가 공개인지 비공개인지 (배포 방식에 영향)
7. `PENDING` 댓글을 먼저 보여 줄지 숨길지
8. `terraform apply`를 사용자 PC에서 할지, 세션에 NCP 접근을 허용할지

## 참고 자료

- 서버 사양과 정지 정책: https://guide.ncloud-docs.com/docs/server-spec-vpc
- CLOVA Studio 모델: https://guide.ncloud-docs.com/docs/clovastudio-model
- CLOVA Studio 호출 한도: https://guide.ncloud-docs.com/docs/clovastudio-ratelimiting
- Chat Completions v3: https://api.ncloud-docs.com/docs/clovastudio-chatcompletionsv3
- 임베딩 v2: https://api.ncloud-docs.com/docs/clovastudio-embeddingv2
- 크레딧 이용 안내: https://ncloud.com/main/creditInfo
- Terraform 프로바이더: https://registry.terraform.io/providers/NaverCloudPlatform/ncloud/latest/docs
- 가정 단가의 출처 (리셀러, g2 세대, 미검증): https://www.ncloud24.com/index.php/navercloud/ssd_server
