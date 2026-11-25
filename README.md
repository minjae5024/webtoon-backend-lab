# webtoon-backend-lab

가상의 연재형 콘텐츠 플랫폼 백엔드다. 작품 → 회차 → 조회·구매·댓글·알림 흐름을 만든다. 기능 목록을 채우는 것보다 세 가지 문제를 측정하고 개선한 기록을 남기는 것이 목적이다. 작품과 회원은 모두 가상의 더미 데이터다.

> 상태 (2026-11-23): 구현과 로컬 검증까지 끝났다. 서버에서의 측정은 아직 하지 않았다. 측정 수치는 측정한 뒤에만 `docs/problems/`에 채운다.

## 다루는 문제

| 문제 | 질문 | 비교하는 방식 | 기록 |
|---|---|---|---|
| 정시 공개 트래픽 | 캐시가 동시에 만료될 때 몰리는 요청을 어떻게 막는가 | 캐시 없음, TTL, 분산 락, 공개 구간 키 + 사전 적재 | [01](docs/problems/01-정시-공개-트래픽.md), [ADR 0006](docs/adr/0006-정시-공개-캐시는-공개-구간-키와-사전-적재로-막는다.md) |
| 조회수·좋아요 집계 | 정합성을 어디까지 포기하고 성능을 얻는가 | 매번 UPDATE, Redis 분 단위 버킷 + Spring Batch, 앱 메모리 | [02](docs/problems/02-조회수-좋아요-집계.md), [ADR 0008](docs/adr/0008-조회수는-redis-버킷과-배치로-좋아요는-원본과-함께-고친다.md) |
| 유료 회차 구매 | 동시 요청에서 중복 결제를 어떻게 막는가 | 제어 없음, 비관적 락, 낙관적 락, 조건부 차감 (+ 멱등키, 유니크 제약) | [03](docs/problems/03-유료-회차-구매.md), [ADR 0007](docs/adr/0007-구매는-멱등키-지갑-조건부-차감-유니크-제약으로-막는다.md) |

확장 항목

- Kafka 새 회차 알림: 아웃박스, 구독자 범위 분배, 멱등 적재, DLQ ([ADR 0009](docs/adr/0009-새-회차-알림은-아웃박스-범위-분배-멱등-적재로-보낸다.md))
- LLM 댓글 판별: 요청 경로에서 떼어 낸 판별 대기열, 서킷 브레이커 ([ADR 0010](docs/adr/0010-llm-댓글-판별은-요청-경로에서-떼어-pending-큐로-처리한다.md))
- 분위기 검색: pgvector 벡터 검색과 키워드 검색의 RRF 결합 ([ADR 0011](docs/adr/0011-분위기-검색은-벡터와-키워드-순위를-rrf로-합친다.md))

방식은 설정값(`CACHE_STRATEGY`, `VIEW_COUNT_MODE`, `PURCHASE_LOCK`)으로 바꾼다. 같은 배포본으로 번갈아 측정하기 위해서다.

## 구성

```mermaid
flowchart LR
  client["k6 / 클라이언트"] --> nginx
  subgraph EDGE["edge-1 (공인 IP)"]
    nginx["nginx"]
    obs["Prometheus · Grafana · Loki"]
  end
  subgraph APP["app-1 (부하 테스트 때 app-2, app-3)"]
    api["api"]
    worker["worker (app-1만)"]
  end
  subgraph DB["db-1, db-2"]
    mysqlp[("MySQL 원본")]
    mysqlr[("MySQL 복제본")]
  end
  subgraph MID["mid-1"]
    rcache[("Redis 캐시용")]
    rcount[("Redis 집계용")]
    kafka[["Kafka"]]
    pg[("PostgreSQL + pgvector")]
  end
  nginx --> api
  api --> rcache & rcount & pg & kafka
  api -->|쓰기| mysqlp
  api -->|읽기 전용 트랜잭션| mysqlr
  kafka --> worker
  worker --> mysqlp
  mysqlp -. 비동기 복제 .-> mysqlr
```

- 네이버 클라우드 플랫폼(NCP)에 Terraform으로 만든다. 저장소와 앱은 사설 서브넷에 두고, `edge-1`만 공인 IP를 가진다. ([ADR 0002](docs/adr/0002-사설-서브넷과-nat-gateway.md))
- 서버마다 역할별 Docker Compose를 SSH 스크립트로 배포한다. ([ADR 0012](docs/adr/0012-배포는-역할별-compose와-ssh-스크립트로-한다.md))
- 스택: Java 21, Spring Boot 4.1, MySQL 8.4, Redis 7, Kafka 4.0, PostgreSQL 17 + pgvector, Spring Batch, Resilience4j, Prometheus, Grafana, Loki, k6

## 저장소 구조

| 경로 | 내용 |
|---|---|
| `app/` | Spring Boot 애플리케이션 |
| `infra/terraform/` | NCP 리소스. 예행·본 가동·부하 테스트 구성을 변수로 바꾼다 |
| `infra/compose/` | 서버 역할별 Docker Compose와 모니터링 설정, 로컬 개발용 구성(`local/`) |
| `infra/deploy/` | 배포·복제 연결·데이터 적재 스크립트, 로컬 예행(`rehearsal/`) |
| `loadtest/` | k6 시나리오, 실행 스크립트, 장애 주입 스크립트 |
| `tools/datagen/` | 더미 데이터 생성기 (작품 1천, 회차 10만, 회원 100만) |
| `docs/` | 설계 문서, ADR, 문제별 기록, 장애 회고, 기술 메모, AI 활용 기록 |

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

- [전체 설계](docs/design.md)
- [설계 결정 (ADR)](docs/adr/)
- [문제별 측정 기록](docs/problems/), [장애 회고](docs/incidents/)
- [로드맵](docs/roadmap.md), [본 가동 실험 계획](docs/experiment-plan.md), [실험 현황판](docs/experiments/README.md), [실험 일지](docs/experiments/journal.md)
- [포트폴리오 요약](docs/portfolio.md): 문제별로 한 일과 결과, 근거 문서
- [기술 메모](docs/notes/): Redis, MySQL 락·복제, Spring Batch, Kafka, RabbitMQ, Resilience4j, pgvector, Terraform, Prometheus·Loki, k6
- [서버 배포 절차](infra/deploy/README.md), [부하 테스트와 장애 주입](loadtest/README.md)
- [AI 활용 기록](docs/ai-log.md): 무엇을 맡겼고 어떻게 검증했는지, AI가 틀린 사례
