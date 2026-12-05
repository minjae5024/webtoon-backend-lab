# 웹툰 플랫폼 백엔드 실험

남은 클라우드 크레딧과 AI 에이전트로 실무와 비슷한 서버 환경을 구성하고, 웹툰 플랫폼 시나리오를 가정해 트래픽 급증과 장애를 재현하고 측정한 학습 프로젝트

| 항목 | 내용 |
|---|---|
| 기간 | 2026.11.23 ~ 11.29, 서버 가동 약 78시간 |
| 환경 | 네이버 클라우드(NCP) 서버 8대(Kafka 브로커 실험 때 11대), 가상 데이터 회원 100만, 회차 10만 |
| 실험 | 33개 수행, 핵심 3개는 방식마다 4 ~ 8회 반복한 중앙값 |
| 역할 | 개인 프로젝트. 실험 기획, 범위와 구성 결정, 실험 중 판단(처리 한계 측정 순서, DB 디스크 증설, Nginx 수정 순서). 설계 초안, 구현, 실험 실행은 AI 에이전트(Claude)와 분담([AI 활용 기록](docs/ai-log.md)) |
| 기술 | Java 21, Spring Boot 4.1, Spring Batch, MySQL 8.4(원본, 복제본), Redis 7, Kafka 4.0, Nginx, Docker Compose, Terraform, k6, Prometheus, Grafana |

## 결과 요약

| 주제 | 결과 | 기록 |
|---|---|---|
| 정시 공개 | 초당 7,000건 급증에서 공개 후 새 회차가 조회되기까지 TTL 캐시 약 55초, 사전 적재 122 ms(정각 일제 공개 가정) | [문제 1](docs/problems/01-정시-공개-트래픽.md) |
| 동시 구매 | 한 지갑에 몰린 구매에서 조건부 차감으로 잔액 불일치 0건, p95 209 ms(비관적 락 192 ms, 낙관적 락 698 ms) | [문제 3](docs/problems/03-유료-회차-구매.md) |
| 조회수 집계 | 조회마다 UPDATE는 초당 약 3,460건에서 한계, Redis 버킷과 Spring Batch로 7,900건 넘게 처리, 반영률 100% | [문제 2](docs/problems/02-조회수-좋아요-집계.md) |
| 처리 한계 | 앱 서버 3대(2코어)로 초당 10,000건, 실패 0%. 7,000건에서 멈춘 원인을 DB 디스크 IOPS와 Nginx 연결 상한으로 확인 후 해소 | [A0](docs/experiments/A0-한계-지점.md), [장애 회고 01](docs/incidents/01-원본-디스크-IOPS-버스트-소진.md) |
| DB 장애 | 복제본 중지 시 실패 38.86%에서 원본 전환 후 0%, 원본 장애 시 승격으로 쓰기 복구 2분 30초 | [장애 회고](docs/incidents/) |
| 메시지 유실 | Kafka 브로커 3대에서 리더 강제 종료 4회, 확인받은 메시지 유실 0건, 중복 0건 | [G1](docs/experiments/G1-Kafka-브로커-종료.md) |

수치는 모두 실제 측정값. 측정 조건은 각 기록에, 방식별 그래프는 [docs/graphs](docs/graphs/README.md)에 정리

## 구성

```mermaid
flowchart LR
  k6["k6<br/>부하 발생기"] --> nginx["Nginx<br/>분배, 요청 제한"]
  nginx --> api["Spring Boot API<br/>서버 3대"]
  api -- "쓰기" --> primary[("MySQL 원본")]
  api -- "읽기 전용 트랜잭션" --> replica[("MySQL 복제본")]
  primary -. "비동기 복제" .-> replica
  api --> redis[("Redis<br/>캐시, 집계")]
  redis -. "조회수 버킷" .-> worker["Worker<br/>Spring Batch, 알림"]
  worker --> primary
  worker <--> kafka[["Kafka"]]
```

- 저장소와 앱은 사설 서브넷, 공인 IP는 입구 서버 하나. 외부에는 읽기 전용 GET만 공개
- 서버는 Terraform으로 생성, 역할별 Docker Compose를 SSH 스크립트로 배포
- 지표는 Prometheus, 로그는 Loki로 수집, 실험 구간마다 Grafana에 주석 기록

## 핵심 문제와 설계 판단

| 문제 | 비교한 방식 | 선택과 근거 |
|---|---|---|
| 정시 공개 | 캐시 없음, TTL, 분산 락, 공개 시각 반영 키와 사전 적재 | 사전 적재. TTL과 락은 공개 직후 '공개 전' 값을 TTL만큼 반환. 측정 뒤 작품마다 다른 공개 시각에 맞게 작품별 버전 키와 일정 기반 사전 적재로 변경([ADR 0017](docs/adr/0017-공개-시각이-작품마다-다를-때의-캐시.md), 로컬 테스트까지) |
| 동시 구매 | 제어 없음(비교용), 비관적 락, 낙관적 락, 조건부 차감 | 조건부 차감 UPDATE와 멱등키, 유니크 제약. 확인과 차감을 SQL 한 문장으로 끝내 그 사이에 애플리케이션을 거치지 않음. 낙관적 락은 경합 시 재시도 12만 회 초과([ADR 0007](docs/adr/0007-구매는-멱등키-지갑-조건부-차감-유니크-제약으로-막는다.md)) |
| 조회수 집계 | 조회마다 UPDATE, Redis 분 단위 버킷과 Spring Batch, 앱 메모리 | Redis 버킷. 처리량 2배 이상, 배치 중 worker 종료에도 반영률 100%. 대신 집계 Redis가 멈추면 그 사이 조회수 손실(3분에 33.2%)([ADR 0008](docs/adr/0008-조회수는-redis-버킷과-배치로-좋아요는-원본과-함께-고친다.md)) |
| 새 회차 알림 | 아웃박스, Kafka와 RabbitMQ | 공개 상태 전환과 같은 트랜잭션에 아웃박스 기록, Kafka로 구독자 1,000명씩 분배, 유니크 제약으로 중복 방지. 실제 공개 1회에 알림 115만 건을 6분 22초에 적재([ADR 0009](docs/adr/0009-새-회차-알림은-아웃박스-범위-분배-멱등-적재로-보낸다.md)) |

방식은 설정값(`CACHE_STRATEGY`, `PURCHASE_LOCK`, `VIEW_COUNT_MODE`)으로 바꿔 같은 배포본으로 번갈아 측정

## 주요 API

| 메서드 | 경로 | 내용 |
|---|---|---|
| GET | `/series/{id}/episodes`, `/updates/today` | 회차 목록, 오늘 공개분(정시 공개 캐시) |
| GET | `/episodes/{id}` | 회차 본문, 조회수 기록, 유료 회차 구매 확인 |
| POST | `/episodes/{id}/purchase` | 유료 회차 구매, `Idempotency-Key` 헤더 필수 |
| POST, DELETE | `/episodes/{id}/like` | 좋아요, 취소 |
| POST, PATCH | `/admin/episodes`, `/admin/episodes/{id}` | 회차 등록, 공개 시각 변경 |

인증은 범위에서 제외, 회원은 `X-Member-Id` 헤더로 구분. 오류 응답은 RFC 9457 형식. 전체 목록은 [설계 문서 5장](docs/design.md)

## 실험 진행 방법

- 입구 서버에 실험 실행기를 두고 계획을 연속 실행, 묶음마다 기본 설정에서 시작하고 끝나면 장애 주입과 설정을 되돌림
- 처리 한계 측정, Kafka 서버 생성, 원본 DB 중지처럼 지켜봐야 하는 실험은 실행기에서 빼고 따로 진행
- 실험이 다른 실험의 조건을 바꾼 일(실험 회차가 '오늘 공개' 목록을 부풀림)을 응답 크기와 서버 지표로 찾아 영향받은 실험을 다시 측정([장애 회고 08](docs/incidents/08-실험-회차가-오늘-공개-목록을-부풀림.md))
- 전체 목록과 결과는 [실험 현황판](docs/experiments/README.md), 날짜별 진행은 [실험 일지](docs/experiments/journal.md)

## 실행과 테스트

Java 21과 Docker 필요. 앱이 쓰는 저장소를 Docker Compose로 띄운 뒤 실행

```bash
cp .env.example .env   # .env에 비밀번호 입력
docker compose --env-file .env -f infra/compose/local/docker-compose.yml up -d --wait
cd app && ./gradlew bootRun
```

```bash
cd app && ./gradlew build   # Testcontainers로 MySQL, Redis, Kafka, PostgreSQL을 띄워 통합 테스트
```

CI(GitHub Actions)에서 앱, 더미 데이터 생성기, 부하 스크립트, Terraform 테스트 실행, main 병합 시 앱 이미지 빌드

## 문서

| 문서 | 내용 |
|---|---|
| [설계](docs/design.md), [ADR](docs/adr/) | 전체 설계와 설계 결정 17건 |
| [문제별 기록](docs/problems/), [장애 회고](docs/incidents/) | 측정, 대안 비교, 선택 이유, 남은 한계 |
| [기술 메모](docs/notes/README.md) | Redis, MySQL 락과 복제, Spring Batch, Kafka 등의 내부 동작과 실험에서 본 것 |
| [AI 활용 기록](docs/ai-log.md) | 맡긴 일, 검증 방법, AI가 틀린 사례 |
| [배포 절차](infra/deploy/README.md), [부하 테스트](loadtest/README.md) | 서버 배포, 부하와 장애 주입 방법 |
