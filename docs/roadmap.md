# 로드맵

> 기준: 2026-11-25(수), `main` b8ecd4a. 자세한 일정은 [design.md](design.md) 14번, 서버 절차는 [pc-session-runbook.md](rehearsal/pc-session-runbook.md)에 있다.
> 본 가동에서 할 실험 40개와 날짜별 시간표는 [experiment-plan.md](experiment-plan.md), 진행 상황은 [experiments/README.md](experiments/README.md)에 있다.

## 지금 위치

**3일차(11/25).** 서버 없이 할 수 있는 구현과 검증은 모두 끝났다. 서버 예행도 통과했다. 11/26 저녁 본 가동을 기다린다.

| 병합한 PR | 테스트 | ADR | 2차 예행 |
|---|---|---|---|
| 27개 | 96개 | 15건 | 42분, 전 항목 통과 |

## 일정

```mermaid
gantt
  dateFormat YYYY-MM-DD
  axisFormat %m/%d
  todayMarker off
  section 개발
  설계·구현 PR 1~18            :done, 2026-11-23, 1d
  section 서버
  예행 2회, 수정 PR 19~27       :done, 2026-11-24, 1d
  본 가동 준비                  :active, 2026-11-25, 1d
  생성·적재                     :2026-11-26, 1d
  핵심 3개 측정 (증설)          :2026-11-27, 1d
  장애 주입, 알림 켠 측정       :2026-11-28, 1d
  백업·반납 (정오까지)          :crit, 2026-11-29, 12h
  section 정리
  README·성능 그래프·면접 준비  :2026-11-29, 2026-12-06
  지원 마감                     :milestone, crit, 2026-12-06, 0d
```

| 날짜 | 한 일 / 할 일 | 상태 |
|---|---|---|
| 11/23 (월) | 설계, 문제 6개 구현, 배포·모니터링·부하 도구 (PR #1~18) | 완료 |
| 11/24 (화) | 예행 1차는 SSH 22가 막혀 중단, Tailscale 도입. 2차는 42분에 전 항목 통과 (PR #19~27) | 완료 |
| 11/25 (수) | Tailscale 정책 반영, 기존 접속 확인 | **지금** |
| 11/26 (목) 저녁 | 본 가동 서버 생성, 배포, 복제, 전체 데이터 적재 | 예정 |
| 11/27 (금) | 앱 3대와 부하 발생기로 증설, 핵심 3개 전후 측정 | 예정 |
| 11/28 (토) | 장애 주입, 알림을 켠 상태의 측정, 회고 | 예정 |
| 11/29 (일) | 백업, 홈서버 이전, **정오까지 `terraform destroy`** | 예정 |
| ~12/06 | README, 성능 그래프, 기술 정리, 라이브 코딩 연습, 지원서 제출 | 예정 |

서버가 켜지는 시간은 예행 약 1시간, 본 가동 약 66시간(상시 5대, 측정 때 3대 추가)이다.

## 파고드는 문제 6개

모두 구현과 로컬 검증을 끝냈다. 실측값은 본 가동에서 [problems/](problems/)에 채운다.

| 구분 | 문제 | 막는 것 | 비교하는 대안 | 결정 |
|---|---|---|---|---|
| 핵심 1 | 정시 공개 트래픽 | 22:00 동시 공개 때 캐시가 비면서 DB로 몰리는 요청 | `none` · `ttl` · `lock` · `prewarm` | [ADR 0006](adr/0006-정시-공개-캐시는-공개-구간-키와-사전-적재로-막는다.md) |
| 핵심 2 | 조회수·좋아요 집계 | 정합성을 늦추는 만큼 DB 쓰기를 줄인다 | `direct` · `redis` · `memory` + Spring Batch | [ADR 0008](adr/0008-조회수는-redis-버킷과-배치로-좋아요는-원본과-함께-고친다.md) |
| 핵심 3 | 유료 회차 구매 | 같은 구매가 동시에 들어와도 한 번만 차감 | 멱등키 + `none` · `pessimistic` · `optimistic` · `conditional` | [ADR 0007](adr/0007-구매는-멱등키-지갑-조건부-차감-유니크-제약으로-막는다.md) |
| 확장 | 새 회차 알림 | 구독자 전원에게 중복 없이, 실패는 재시도 | Kafka, 아웃박스, 범위 분배, DLQ | [ADR 0009](adr/0009-새-회차-알림은-아웃박스-범위-분배-멱등-적재로-보낸다.md) |
| 확장 | LLM 댓글 판별 | 외부 API가 느리거나 실패해도 댓글 작성은 그대로 | PENDING 큐, 서킷 브레이커, CLOVA Studio | [ADR 0010](adr/0010-llm-댓글-판별은-요청-경로에서-떼어-pending-큐로-처리한다.md) |
| 확장 | 분위기 검색 | 벡터와 키워드 검색의 순위를 합친다 | pgvector, HNSW · IVFFlat, RRF | [ADR 0011](adr/0011-분위기-검색은-벡터와-키워드-순위를-rrf로-합친다.md) |

바탕: Terraform(NCP), 역할별 Compose + SSH 배포, Prometheus · Loki · Grafana, k6 시나리오 4개, 장애 주입 7종, Tailscale 관리자 접속.

## 서버 구성

본 가동에서 db·mid는 4코어 16GB, 나머지는 2코어 8GB다. app-2, app-3, load-1은 측정할 때만 만든다.

```mermaid
flowchart LR
  ext["외부 요청"] --> nginx
  k6["load-1 · k6"] --> nginx
  pc["관리자 PC"] -.->|Tailscale SSH| EDGE
  subgraph EDGE["edge-1 · 공인 IP"]
    nginx["nginx"]
    obs["Prometheus · Loki · Grafana"]
  end
  nginx --> app["app-1 ~ app-3 · Spring Boot"]
  app -->|쓰기| p[("db-1 MySQL 원본")]
  app -->|읽기| r[("db-2 MySQL 복제본")]
  p -.->|GTID 복제| r
  subgraph MID["mid-1"]
    redis[("Redis 캐시 · 집계")]
    kafka[["Kafka"]]
    pg[("PostgreSQL + pgvector")]
  end
  app --> redis
  app --> kafka
  app --> pg
  app --> clova["CLOVA Studio"]
```

## 크레딧

잔액 199,840원 기준이고 부가세는 별도다. 사용액이 크레딧 안이면 부가세는 붙지 않는다.

```mermaid
pie showData
  "쓴 금액 (추정)" : 940
  "본 가동 상시 5대" : 68300
  "증설 3대" : 14300
  "CLOVA 상한" : 5000
  "여유" : 111300
```

| 항목 | 금액 | 근거 |
|---|---|---|
| 쓴 금액 | 약 940원 | 예행 2회 약 770원(켠 시간으로 계산) + CLOVA 문장 생성 약 169원 |
| 본 가동 상시 5대 | 68,300원 | 66시간 |
| 증설 3대 | 14,300원 | 30시간 |
| CLOVA | 5,000원 | 상한. 임베딩 색인은 약 22원 |
| 여유 | 약 111,300원 | 측정 연장, 사양 상향에 쓴다 |

- 쓴 금액은 추정이다. 콘솔 잔액은 늦게 반영된다.
- [design.md](design.md) 8.4의 여유 약 108,200원은 예행 비용을 4,000원으로 잡은 값이다. 위 표는 실제 예행 시간으로 다시 계산했다.
- 예산 알림은 16만 원(80%)에 걸었다.
- 실험 계획은 증설 서버 3대를 계속 켜 두고 Kafka 서버 3대를 하루 더하는 것으로 잡았다. 그대로 하면 합계는 약 110,000원, 여유는 약 89,900원이 된다([experiment-plan.md](experiment-plan.md) 6). 사용자 확인 전이다.

## 남은 일

서버 작업은 PC의 Claude 세션이 절차서대로 하고 클라우드 세션에 보고한다.

| 언제 | 누가 | 할 일 |
|---|---|---|
| 11/25 ~ 26 | 사용자 | 집 PC에서 홈서버 SSH가 그대로 되는지 확인 (Tailscale 정책을 바꾼 뒤) |
| 11/26 저녁 | 사용자 | `terraform apply` 직전에 `tag:serial` 임시 인증 키 만들기 |
| 11/26 저녁 | PC 세션 | 서버 생성 → 배포 → 복제 → 전체 데이터 적재 → 확인 |
| 11/27 ~ 28 | 두 세션 | 측정값과 장애 회고를 [problems/](problems/), [incidents/](incidents/)에 기록. 임베딩 색인(약 22원)은 사용자 확인 후 |
| **11/29 12:00** | **반드시** | **`terraform destroy`, 콘솔에 과금 리소스 0개 확인. 크레딧은 11/30 만료** |
