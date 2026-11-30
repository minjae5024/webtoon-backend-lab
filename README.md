# 웹툰 플랫폼 백엔드 실험

남은 클라우드 크레딧과 AI 에이전트를 활용해 실무와 비슷한 서버 환경을 구성하고, 가정한 웹툰 플랫폼 시나리오에서 생기는 트래픽 급증과 장애를 재현해 측정한 학습 프로젝트다. 기능을 늘리기보다 **정시 공개 급증, 동시 구매, 조회수 집계** 세 문제에 집중해, 방식마다 같은 조건으로 측정하고 고른 근거를 기록했다.

| 항목 | 내용 |
|---|---|
| 기간 | 2026.11.23 ~ 11.29, 서버 가동 약 78시간 |
| 환경 | 네이버 클라우드(NCP) 서버 8대, Kafka 브로커 실험 때 11대. 사설 서브넷, Terraform, 역할별 Docker Compose |
| 데이터 | 가상의 작품 1천, 회차 10만, 회원 100만 |
| 실험 | 40개 계획, 33개 수행(7개는 이유를 적어 제외). 핵심 세 문제는 방식마다 4 ~ 8회 반복한 중앙값 |
| 역할 | 개인 프로젝트. 실험 기획, 범위와 구성 결정, 실험 중 판단(처리 한계 측정 순서, DB 디스크 증설, Nginx 수정 순서)을 맡고, 설계 초안, 구현, 실험 실행은 AI 에이전트(Claude)와 나눠 진행했다. 맡긴 일과 검증 방법은 [AI 활용 기록](docs/ai-log.md)에 있다 |

수치는 모두 실제 측정값이고, 측정 조건(서버 사양, 데이터, 시나리오)은 각 기록에 있다. 서버는 측정 뒤 반납했고, 백업으로 지표를 다시 띄워 값을 확인할 수 있다.

## 결과 요약

| 주제 | 결과 | 기록 |
|---|---|---|
| 처리 한계 | 앱 서버 3대(2코어)로 초당 10,000건, 실패 0%, p95 819 ms. 한계처럼 보인 7,000건은 DB 디스크의 IOPS 버스트 소진과 Nginx 연결 상한이었고, 지표로 찾아 고쳤다 | [A0](docs/experiments/A0-한계-지점.md), [incidents/01](docs/incidents/01-원본-디스크-IOPS-버스트-소진.md) |
| 정시 공개 | 초당 7,000건 급증에서 TTL 캐시와 분산 락은 공개 후 약 55초 동안 새 회차가 404, 공개 시각을 반영한 키와 사전 적재는 122 ms 만에 조회. 모든 회차가 정각에 일제히 공개되는 가정에서 쟀다 | [problems/01](docs/problems/01-정시-공개-트래픽.md) |
| 동시 구매 | 비교용으로 둔 제어 없는 설정은 한 지갑에 몰린 구매에서 잔액보다 약 21,000건을 더 팔았다. 조건부 차감은 불일치 0건, p95 209 ms(비관적 락 192 ms, 낙관적 락 698 ms) | [problems/03](docs/problems/03-유료-회차-구매.md) |
| 조회수 집계 | 조회마다 UPDATE하면 초당 약 3,460건에서 멈췄다. Redis 버킷과 Spring Batch는 7,900건 넘게 p95 23 ms, 반영률 100% | [problems/02](docs/problems/02-조회수-좋아요-집계.md) |
| 원본 DB 장애 | 복제본 승격과 앱 재배포로 쓰기 복구 2분 30초, 비동기 복제로 트랜잭션 23개 유실. 원본 커넥션 대기가 앱 스레드를 묶어 복제본으로 가는 읽기도 약 55%가 실패했다 | [incidents/13](docs/incidents/13-D7-원본-장애와-승격.md) |
| 브로커 장애 | Kafka 브로커 3대에서 리더를 네 번 강제 종료해도 확인받은 메시지 유실 0건, 중복 0건 | [G1](docs/experiments/G1-Kafka-브로커-종료.md) |

방식별 비교 그래프는 [docs/graphs](docs/graphs/README.md)에 있다.

## 서버 구성

```mermaid
flowchart TB
  user["인터넷<br/>읽기 전용 GET만"]
  load["load-1, s8-g3<br/>k6 부하 발생기"]
  admin["관리자 PC"]

  subgraph EDGE["edge-1, s2-g3, 유일한 공인 IP"]
    direction LR
    nginx["nginx<br/>경로 제한, 분배, 요청 제한"]
    obs["Prometheus, Loki, Grafana"]
    runner["실험 실행기<br/>계획 큐, 되돌리기"]
  end

  subgraph APPS["app-1 ~ app-3, s2-g3"]
    direction LR
    api["Spring Boot API"]
    worker["worker, app-1만<br/>배치, 아웃박스 릴레이, 알림 소비"]
  end

  subgraph DBS["db-1, db-2, s4-g3, SSD 1,000GB"]
    direction LR
    primary[("MySQL 원본")]
    replica[("MySQL 복제본")]
  end

  subgraph MID["mid-1, s4-g3"]
    direction LR
    rcache[("Redis 캐시")]
    rcount[("Redis 집계")]
    pg[("PostgreSQL<br/>pgvector")]
    kafka[["Kafka"]]
    rabbit[["RabbitMQ<br/>G5 비교용"]]
  end

  kc[["kafka-1 ~ 3, c2-g3<br/>G1 하루만"]]

  user --> nginx
  load --> nginx
  admin -. "Tailscale SSH" .-> runner
  nginx --> api
  runner -. "SSH: 배포, 부하, 장애 주입" .-> APPS
  api -- "쓰기, 트랜잭션 밖 조회" --> primary
  api -- "읽기 전용 트랜잭션" --> replica
  primary -. "비동기 복제" .-> replica
  api --> rcache & rcount & pg
  worker <--> kafka
  worker -.-> rabbit
  worker -.-> kc
```

| 서버 | 사양 | 역할 |
|---|---|---|
| edge-1 | s2-g3 (2 vCPU, 8GB) | 유일한 공인 IP. nginx, Prometheus, Loki, Grafana, 실험 실행기 |
| app-1 ~ app-3 | s2-g3 | Spring Boot. 스케줄 작업과 알림 소비는 app-1(worker)만 한다 |
| db-1, db-2 | s4-g3 (4 vCPU, 16GB), SSD 1,000GB | MySQL 8.4 원본과 복제본 |
| mid-1 | s4-g3 | Redis 두 대(캐시, 집계), Kafka, PostgreSQL + pgvector, RabbitMQ(비교 실험용) |
| load-1 | s8-g3 | k6 부하 발생기 |
| kafka-1 ~ 3 | c2-g3 | Kafka 브로커 장애 실험(G1) 하루만 |

- 네이버 클라우드(NCP)의 서버를 Terraform으로 만들었다. 저장소와 앱은 사설 서브넷에 두고 edge-1만 공인 IP를 가진다([ADR 0002](docs/adr/0002-사설-서브넷과-nat-gateway.md)). 외부에서는 읽기 전용 GET만 통과한다.
- 서버마다 역할별 Docker Compose를 SSH 스크립트로 배포했다([ADR 0012](docs/adr/0012-배포는-역할별-compose와-ssh-스크립트로-한다.md)). 관리자 접속은 Tailscale로만 받았다([ADR 0015](docs/adr/0015-관리자-접속은-tailscale로-한다.md)).
- 쓰기와 트랜잭션 밖 조회는 원본으로, 읽기 전용 트랜잭션은 복제본으로 보낸다([ADR 0004](docs/adr/0004-읽기-전용-트랜잭션을-복제본으로-보낸다.md)).
- 스택: Java 21, Spring Boot 4.1, MySQL 8.4, Redis 7, Kafka 4.0, PostgreSQL 17 + pgvector, Spring Batch, Resilience4j, Prometheus, Loki, Grafana, k6, Terraform
- 비용: NCP 크레딧 약 16만 원. 서버 구성별 시간당 요금은 Terraform으로 계산해 예산 안에서 증설을 정했다(`infra/terraform/cost.tf`).

## 핵심 문제와 설계 판단

```mermaid
flowchart LR
  subgraph C1["1. 정시 공개"]
    direction TB
    pre["10초마다 일정 기반 사전 적재<br/>공개 1분 전, 그 작품의 새 버전 키"] --> key[("Redis 캐시<br/>공개 예정분까지 담고<br/>목록 키에 작품별 버전")]
    g["GET 목록, 회차<br/>공개 여부는 읽을 때 판단"] --> key
    key -- "없을 때만, 분산 락을<br/>잡은 한 요청" --> rep[("MySQL 복제본")]
  end
  subgraph C2["2. 조회수"]
    direction TB
    v["조회"] -- "HINCRBY" --> b[("Redis 집계<br/>분 단위 버킷")]
    b -- "닫힌 버킷을 Spring Batch가<br/>10초마다 반영" --> vc[("MySQL 원본<br/>조회수")]
  end
  subgraph C3["3. 유료 구매"]
    direction TB
    p["POST 구매<br/>Idempotency-Key"] --> idem[("멱등 기록 선점<br/>PK(회원, 키)")]
    idem -- "새 키만" --> w["한 트랜잭션<br/>조건부 차감 WHERE balance >= 가격<br/>구매, 원장, 응답 저장"]
    w --> pu[("구매<br/>UNIQUE(회원, 회차)")]
  end
  C1 ~~~ C2 ~~~ C3
```

| 문제 | 비교한 방식 | 고른 방식과 이유 | 기록 |
|---|---|---|---|
| 정시 공개 트래픽 | 캐시 없음, TTL, 분산 락, 공개 구간 키 + 사전 적재 | 공개 구간 키 + 사전 적재. TTL과 락은 빠르지만 공개 직후 "공개 전" 값을 TTL만큼 돌려준다. 공개 시각을 미리 안다는 점을 키 설계에 넣었다. 측정은 일제 공개 가정이었고, 뒤에 작품마다 분 단위로 다른 공개에 맞게 작품별 버전 키와 일정 기반 사전 적재로 바꿨다(로컬 테스트까지) | [01](docs/problems/01-정시-공개-트래픽.md), [ADR 0006](docs/adr/0006-정시-공개-캐시는-공개-구간-키와-사전-적재로-막는다.md), [ADR 0017](docs/adr/0017-공개-시각이-작품마다-다를-때의-캐시.md) |
| 조회수, 좋아요 집계 | 매번 UPDATE, Redis 분 단위 버킷 + Spring Batch, 앱 메모리 | Redis 버킷. 처리량이 2배 넘게 늘고, 배치 도중 worker가 죽어도 반영률 100%다. 대신 집계 Redis가 멈추면 그동안의 조회수를 잃는다(3분에 33.2%) | [02](docs/problems/02-조회수-좋아요-집계.md), [ADR 0008](docs/adr/0008-조회수는-redis-버킷과-배치로-좋아요는-원본과-함께-고친다.md) |
| 유료 회차 구매 | 제어 없음(비교용), 비관적 락, 낙관적 락, 조건부 차감 (+ 멱등키, 유니크 제약) | 조건부 차감. 잔액 확인과 차감을 한 문장으로 끝내 락을 쥔 채 앱으로 돌아오지 않는다. 낙관적 락은 한 지갑에 몰리면 재시도가 12만 번을 넘었다 | [03](docs/problems/03-유료-회차-구매.md), [ADR 0007](docs/adr/0007-구매는-멱등키-지갑-조건부-차감-유니크-제약으로-막는다.md) |

방식은 설정값(`CACHE_STRATEGY`, `VIEW_COUNT_MODE`, `PURCHASE_LOCK`)으로 바꿔, 같은 배포본으로 번갈아 측정했다.

## 새 회차 알림

```mermaid
flowchart LR
  pub["회차 공개<br/>(상태 전환)"] -- "같은 트랜잭션" --> outbox[("outbox_event")]
  outbox -- "릴레이 500ms마다<br/>FOR UPDATE SKIP LOCKED" --> t1[["episode.published<br/>파티션 3"]]
  t1 -- "분배 소비자<br/>구독자 1,000명씩 범위로" --> t2[["notification.send<br/>파티션 6"]]
  t2 -- "발송 소비자<br/>INSERT IGNORE + 푸시" --> inbox[("notification<br/>UNIQUE(회원, 회차, 종류)")]
  t2 -- "재시도 3회(200ms부터 두 배)도 실패" --> dlq[["notification.send.dlq"]]
  dlq -. "원인을 고친 뒤<br/>관리자 되돌리기" .-> t2
```

- 공개와 알림 이벤트를 한 트랜잭션에 쓰고(아웃박스), Kafka로는 적어도 한 번 보낸다. 중복은 알림 표의 유니크 인덱스가 막는다([ADR 0009](docs/adr/0009-새-회차-알림은-아웃박스-범위-분배-멱등-적재로-보낸다.md)).
- 실제 22:00 공개(113개 회차)에서 알림 1,154,984건을 6분 22초에 모두 적재했다. Kafka가 같은 소비자 수의 RabbitMQ보다 1.4 ~ 1.6배 빨랐다([G5](docs/experiments/G5-Kafka와-RabbitMQ.md)).
- 브로커 장애 실험에서 오류로 응답한 메시지가 실제로는 저장된 경우를 확인했다. 보내는 쪽의 재전송만으로는 중복이 생기므로 받는 쪽에서 멱등 적재로 막았다([G1](docs/experiments/G1-Kafka-브로커-종료.md)).

이 밖에 LLM 댓글 판별(요청 경로에서 떼어 낸 판별 대기열과 서킷 브레이커, [ADR 0010](docs/adr/0010-llm-댓글-판별은-요청-경로에서-떼어-pending-큐로-처리한다.md))과 분위기 검색(pgvector 벡터 검색과 키워드 검색의 RRF 결합, [ADR 0011](docs/adr/0011-분위기-검색은-벡터와-키워드-순위를-rrf로-합친다.md))도 만들었다.

## 주요 API

인증은 범위에서 뺐고 회원은 `X-Member-Id` 헤더로 구분한다. 외부에서는 읽기 전용 GET만 통과하고 나머지는 내부 대역에서만 받는다. 전체 목록은 [설계 문서 5장](docs/design.md)에 있다.

| 메서드 | 경로 | 내용 | 관련 문제 |
|---|---|---|---|
| GET | `/series`, `/series/{id}/episodes`, `/updates/today` | 작품 목록, 회차 목록, 오늘 공개분 | 정시 공개 |
| GET | `/episodes/{id}` | 회차 본문, 조회수 기록, 유료 회차는 구매 확인(없으면 402) | 정시 공개, 집계 |
| POST | `/episodes/{id}/purchase` | 유료 회차 구매. `Idempotency-Key` 헤더 필수 | 구매 |
| POST, DELETE | `/episodes/{id}/like` | 좋아요, 취소 | 집계 |
| GET | `/rankings/realtime` | 실시간 인기 순위 | 집계 |
| POST, GET | `/episodes/{id}/comments` | 댓글 작성(LLM 판별은 비동기), 목록 | 댓글 판별 |
| GET | `/members/me/notifications` | 새 회차 알림 | 알림 |
| POST, PATCH | `/admin/episodes`, `/admin/episodes/{id}` | 회차 등록, 공개 시각 변경 | 정시 공개, 알림 |

오류 응답은 RFC 9457(Problem Details) 형식이다.

## 실험

실험 40개를 계획하고 33개를 했다. 목록과 결과는 [실험 현황판](docs/experiments/README.md), 날짜별 진행은 [실험 일지](docs/experiments/journal.md)에 있다.

| 묶음 | 실험 | 예 |
|---|---|---|
| 핵심 반복 측정 | A1 ~ A3, H6 | 정시 공개, 조회수, 구매를 방식마다 4 ~ 8번. 입구 1초 캐시 |
| 장애 주입 | C2, C3, D1, D2, D4 ~ D7, M1, M2, H1 | Redis, 복제본, 앱, 원본 중지, 네트워크 지연, 단절, 시계 어긋남 |
| 메시지 브로커 | G1, G2, G5, M3, D3 | 브로커 종료, 느린 소비와 재조정, Kafka와 RabbitMQ |
| 확장과 배포 | A0, B1 ~ B4, C1, E1, E2, F1, H2, H4, M4, S1 | 서버 수, 풀 크기, 가상 스레드, 요청 제한, 복제 지연, 부하 중 배포, 스키마 변경, 느린 서버 |

장애 주입에서 가설과 다르게 움직인 것은 [장애 회고](docs/incidents/)에 원인과 함께 적었다. 예를 들어 복제본이 패킷을 버리자 앱 스레드가 묶여 경로와 상관없이 거의 모든 요청이 실패했고(5분 중 2분 주입에 실패 38.90%), 복제본 넘기기와 소켓 대기 한도로 1.89%까지 낮췄다([incidents/07](docs/incidents/07-M1-네트워크-장애.md)).

### 실험 진행 방법

- 실험 실행기를 edge-1에 두어 PC를 켜 두지 않고도 계획을 연속으로 돌렸다([ADR 0016](docs/adr/0016-실험-실행기를-edge-1에-둔다.md)). 계획 생성기(`loadtest/plans/auto.py`)가 매시 정각 재현과 22:00 실제 공개를 먼저 자리 잡고 남는 시간에 실험 묶음을 채운다. 묶음마다 기본 설정에서 시작하고, 멈추면 주입과 설정을 되돌린다.
- 사람이 지켜봐야 하는 실험(처리 한계 측정, Kafka 서버 생성, 원본 DB 중지)은 실행기에 넣지 않고 따로 진행했다.
- 부하는 k6, 지표는 Prometheus, 로그는 Loki로 모으고 실험마다 Grafana에 구간 주석을 남겼다. 반납 전에 세 번 백업해, 반납 뒤에도 `infra/deploy/replay.sh`로 지표를 다시 띄워 값을 확인할 수 있다.
- 실험이 다른 실험의 조건을 바꾼 일(실험 회차가 '오늘 공개' 목록을 부풀림, 구매 실험이 지갑을 비움)을 응답 크기와 서버 지표로 찾아, 영향받은 측정을 다시 쟀다([incidents/08](docs/incidents/08-실험-회차가-오늘-공개-목록을-부풀림.md)).

### AI 활용

설계 초안, 구현, 실험 진행에 AI 에이전트(Claude)를 활용했다. 작업마다 무엇을 맡겼는지, 어떻게 검증했는지, AI가 틀린 사례를 [docs/ai-log.md](docs/ai-log.md)에 남겼다.

## 저장소 구조

| 경로 | 내용 |
|---|---|
| `app/` | Spring Boot 애플리케이션 |
| `infra/terraform/` | NCP 리소스. 예행, 본 가동, 부하 테스트, Kafka 클러스터 구성을 변수로 바꾼다 |
| `infra/compose/` | 서버 역할별 Docker Compose와 모니터링 설정, 로컬 개발용 구성(`local/`) |
| `infra/deploy/` | 배포, 복제 연결, 데이터 적재, 승격, 실험 실행기, 백업과 다시 띄우기, 로컬 예행(`rehearsal/`) |
| `loadtest/` | k6 시나리오, 실행 스크립트, 장애 주입, 실험 SQL, 계획 생성기 |
| `tools/datagen/` | 더미 데이터 생성기 (작품 1천, 회차 10만, 회원 100만) |
| `tools/graphs/` | 성능 그래프 생성기. 값이 기록과 같은지 테스트로 본다 |
| `docs/` | 설계 문서, ADR, 문제별 기록, 실험 기록, 장애 회고, 기술 메모, AI 활용 기록 |

## 로컬 실행

Java 21과 Docker가 필요하다. 앱이 쓰는 저장소(MySQL, Redis 두 대, Kafka, PostgreSQL)를 Docker Compose로 띄우고 앱을 실행한다.

`.env.example`을 `.env`로 복사하고 비밀번호를 정해 넣는다. `.env`는 git에서 제외되어 있다.

```bash
cp .env.example .env
```

```bash
docker compose --env-file .env -f infra/compose/local/docker-compose.yml up -d --wait
```

```bash
cd app && ./gradlew bootRun
```

```bash
curl -s localhost:8080/actuator/health
```

앱이 뜰 때 Flyway가 스키마를 만든다. 더미 데이터는 `tools/datagen/README.md`의 방법으로 넣는다.

## 테스트

```bash
cd app && ./gradlew build
```

- 통합 테스트는 Testcontainers로 MySQL, Redis, Kafka, PostgreSQL을 띄운다. 테스트 JVM은 `Asia/Seoul` 시간대로 돈다(시간대에 기대는 코드를 잡기 위해서다).
- 더미 데이터 생성기: `cd tools/datagen && python -m unittest discover -s tests -t .`
- Terraform: `cd infra/terraform && terraform test` (가짜 프로바이더라 자격 증명이 필요 없다)
- 배포 예행: `infra/deploy/rehearsal/run.sh up`, `smoke`, `down`. 서버의 고정 IP를 가진 Docker 네트워크에서 배포 스크립트를 그대로 돌린다.

CI(GitHub Actions)는 위 테스트를 모두 돌리고, main에 병합되면 앱 이미지를 GHCR에 올린다.

## 문서

- [전체 설계](docs/design.md), [설계 결정 (ADR)](docs/adr/)
- [문제별 측정 기록](docs/problems/), [장애 회고](docs/incidents/)
- [실험 현황판](docs/experiments/README.md), [실험 일지](docs/experiments/journal.md), [본 가동 실험 계획](docs/experiment-plan.md)
- [성능 그래프](docs/graphs/README.md): 기록의 값을 그린 그래프. `tools/graphs/build.py`로 만든다
- [기술 메모](docs/notes/README.md): Redis, MySQL 락, 복제, Spring Batch, 커넥션 풀과 스레드, nginx, Kafka, RabbitMQ, Resilience4j, pgvector, Terraform, Prometheus, Loki, k6. 기술마다 내부 동작, 본 가동에서 본 것
- [서버 배포 절차](infra/deploy/README.md), [부하 테스트와 장애 주입](loadtest/README.md)
- [AI 활용 기록](docs/ai-log.md)
