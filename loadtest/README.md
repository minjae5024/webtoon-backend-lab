# 부하 테스트와 장애 주입

k6 시나리오, 실행 스크립트, 장애 주입 스크립트다. 전부 사용자 PC에서 실행하고, k6는 부하 발생기(`load-1`)에서 Docker로 돈다. 도구 선택 근거는 [ADR 0013](../docs/adr/0013-부하-테스트는-k6로-한다.md)에 있다.

| 파일 | 하는 일 |
|---|---|
| `run.sh ids` | 대상 ID(작품, 무료·유료·인기 회차, 잔액이 넉넉한 회원, 다음 공개 회차)를 복제본에서 뽑아 `load-1`에 둔다 |
| `run.sh <시나리오> [이름=값 ...]` | 시나리오를 돌리고 `results/`에 k6 요약(JSON)과 측정 조건(Markdown)을 남긴다 |
| `run.sh start <시나리오> [이름=값 ...]` | 시나리오를 load-1에서 떼어 놓고 돌린다. PC를 꺼도 계속 돈다(밤새 도는 측정) |
| `run.sh collect <testid>` | `start`로 띄운 시나리오가 끝나기를 기다려 결과를 가져온다. 중간에 끊겨도 다시 실행하면 된다 |
| `run.sh running` | load-1에서 돌고 있는 시나리오 |
| `run.sh schedule-publish [COUNT=100] [AT=...] [SPREAD_MIN=0]` | 다음 정각(또는 `AT`)에 공개할 회차를 등록하고 `ids`를 다시 뽑는다. 22:00이 아닌 시각에 정시 공개를 재현한다. `SPREAD_MIN=N`이면 `AT`부터 N분 동안 1분 간격으로 흩어 등록한다 |
| `run.sh verify-purchases` | 구매 측정 뒤 잔액과 원장이 맞는지 점검한다 |
| `run.sh views-total` | 원본의 조회수 합계. 조회 측정 전후에 재서 반영률을 본다 |
| `chaos.sh <주입> start\|stop` | 장애를 주입하고 되돌린다. 시각을 `results/chaos.log`와 Grafana 주석에 남긴다 |
| `sql.sh <db-1\|db-2> [--root] <파일> [이름=값 ...]` | 실험용 SQL(`sql/`)을 원본이나 복제본에서 실행한다. 인덱스, 스키마 변경, 버퍼 풀, 복제 스레드 실험 |
| `repl-lag.sh <초> [간격 ms]` | 원본에 시각을 쓰고 복제본에서 읽어 복제 지연을 밀리초 단위로 잰다 |
| `kafka-g1.sh <1\|all> [메시지 수] [초당] [죽이기 전 초]` | Kafka 브로커 3대에서 리더를 죽이며 acks별로 확인받은 메시지의 유실·중복과 끊긴 시간을 센다(실험 G1) |
| `mysql-h1.sh [연결 수] [죽이기 전 초]` | 원본에 번호 붙은 행을 쓰다 원본을 죽이고, 커밋 성공을 받았는데 복제본에 없는 행을 센다(실험 H1). `sql/h1-semisync.sql`로 반동기 복제를 켜고 끈다 |
| `run.sh skip-notifications` | 알림 소비가 멈춘 동안 쌓인 공개 이벤트를 건너뛴다. 알림 실험 앞에서 쓴다 |
| `queue.sh <계획 파일>` | 설정 바꾸기, 배포, 시나리오, 장애 주입, SQL을 계획 순서대로 실행한다. 보통 edge-1의 실행기가 돌린다 |
| `plans/auto.py` | 실행기 계획을 만든다. 정각 재현과 실험 묶음을 시간표에 채운다 |

## 준비

1. Terraform `load_test = true`로 `app-2`, `app-3`, `load-1`을 만든다. 비용이 드므로 예상 비용을 확인한 뒤 실행한다.
2. `infra/deploy/servers.env`에서 `APP_SERVERS="10.10.1.11 10.10.1.12 10.10.1.13"`, `LOAD_SERVER=true`로 바꾸고 `app`, `edge`, `agent`를 다시 배포한다. (`infra/deploy/README.md` 4)
3. 대상 ID를 뽑는다. 데이터를 다시 넣으면 다시 뽑는다.

   ```bash
   loadtest/run.sh ids
   ```

4. 핵심 문제 3개는 알림 소비를 끈 채로 잰다(`docs/design.md` 10). `servers.env`의 `NOTIFICATION_CONSUME=false`로 배포하거나, 떠 있는 앱에서 끈다.

   ```bash
   loadtest/chaos.sh consumers start
   ```

## 시나리오

| 시나리오 | 대상 문제 | 주요 설정 | 비교할 방식 (`servers.env`) |
|---|---|---|---|
| `publish-spike` | 1. 정시 공개 | `PATTERN`(aligned·spread), `PEAK_RPS`(2000), `BASE_RPS`(100), `PUBLISH_AT`(기본 다음 공개 시각), `SKEW`(1.0), `WATCH`(5) | `CACHE_STRATEGY` = none, ttl, lock, prewarm |
| `views-likes` | 2. 조회수·좋아요 | `RATE`(1000), `DURATION`(3m), `HOT_SHARE`(0.8) | `VIEW_COUNT_MODE` = direct, redis, memory |
| `purchase` | 3. 유료 구매 | `MODE`=realistic·contention·duplicate, `BURST`(100), `RATE`, `DURATION` | `PURCHASE_LOCK` = none, pessimistic, optimistic, conditional |
| `mixed` | 전체 기준 처리량, 장애 주입의 배경 부하 | `RATE`(500), `DURATION`(10m) | - |
| `write-read` | 쓴 직후 읽기(실험 C1). 구매 → 열람, 댓글 작성 → 목록 | `RATE`(40), `DURATION`(2m), `RETRY_MS`(20) | 쓰기 부하, 복제 적용 스레드 수 |
| `ramp` | 한계 지점(실험 A0, B1) | `START_RPS`(200), `STEP_RPS`(200), `STEPS`(10), `HOLD`(60초), `STOP_ON_FAIL`(true) | 앱 서버 수, `APP_ENV_*` |

- `publish-spike`은 공개 1분 전부터 평소 부하를 흘리고, 공개 시각에 급증 부하를 넣는다. 공개 시각 5분 안쪽에서 시작한다. 더미 데이터의 공개 시각은 22:00(KST)다.
- `publish-spike`의 `visibility`는 가상 사용자 하나가 공개 시각 전후로 0.2초마다 목록을 확인한다. 새 회차가 처음 보일 때까지 걸린 시간이 `publish_visible_delay_ms`다.
- 본 가동 측정(A1)은 `PATTERN=aligned`, 곧 모든 회차가 한 정각에 일제히 공개된다는 가정으로 쟀다. 그때 쓴 공개 구간 키(ADR 0006)는 정각 공개를 전제로 해서, 정각이 아닌 시각에 공개한 회차는 TTL(60초)만큼 늦게 보일 수 있었다. 로컬 예행에서 실제로 55초가 걸렸다. 지금 코드는 작품별 버전 키와 일정 기반 사전 적재로 바꿨다([ADR 0017](../docs/adr/0017-공개-시각이-작품마다-다를-때의-캐시.md)).
- `PATTERN=spread`는 작품마다 분 단위로 흩어진 공개와 인기 편중을 흉내 낸다. `upcomingSpread`(다음 공개부터 30분 안의 회차)를 공개 시각 순으로 놓고, 공개 구간 내내 `PEAK_RPS`로 "막 공개된"(5초 전 ~ 3분) 회차를 고른다. 작품 순위 r의 무게는 `1/r^SKEW`이고 공개 1분이 지나면 0.3배로 줄인다. `visibility`는 인기 상위 `WATCH`개 회차를 하나씩 맡아 각자의 공개를 지켜본다. 서버를 반납한 뒤에 더해서 아직 돌려 보지 않았다(문법과 시나리오 구성만 Node로 확인했다).
- `purchase`의 `contention`은 `http.batch`로 한 지갑에 `BURST`건을 한꺼번에 보낸다. k6는 기본으로 호스트당 6건까지만 동시에 보내므로 `batchPerHost`를 `BURST`로 늘려 두었다.
- `ramp`는 `mixed`와 같은 요청 구성을 계단처럼 올린다. 요청마다 단계 번호(`step`)를 붙여, 결과에 단계별 처리량·실패율·응답 시간 표가 따로 나온다. 누적 실패율 5% 또는 누적 p95 2초를 30초 넘게 넘으면 멈춘다.
- 정시 공개를 22:00 말고도 재려면 `schedule-publish`로 회차를 등록한 뒤 `publish-spike`를 돌린다. 앱은 공개 2분 전까지만 등록을 받는다.

  ```bash
  loadtest/run.sh schedule-publish COUNT=100
  ```

  흩어진 공개는 이렇게 등록하고 돌린다.

  ```bash
  loadtest/run.sh schedule-publish COUNT=100 SPREAD_MIN=10
  ```

  ```bash
  loadtest/run.sh publish-spike PATTERN=spread
  ```

- 방식을 바꾸려면 `servers.env`를 고치고 앱만 다시 배포한다.

  ```bash
  infra/deploy/deploy.sh app
  ```

## 결과 기록

- `results/<시각>-<시나리오>.md`에 다음을 적는다. 이 값을 `docs/problems/`와 `docs/experiments/`의 표로 옮긴다.
  - 조건: 시나리오 설정, 실행 시각, 앱 서버 수, 측정 방식, 실험용 설정(`APP_ENV_*`)
  - k6 요약: 요청 수, 실패율, 응답 시간 분포, 검사별 통과 수. `ramp`는 단계별 표가 붙는다
  - 구간별 서버 지표(Prometheus): 서버별 CPU, 커넥션 풀 대기, MySQL 실행 중 스레드, JVM 힙, 디스크. `ramp`는 단계마다 한 줄이다
  - 그 구간의 Grafana 링크
- 측정 조건은 시작할 때 `results/<testid>.meta`에 남긴다. `start`와 `collect` 사이에 `servers.env`를 바꿔도 결과에는 시작할 때의 값이 들어간다.
- 서버 사양, 데이터 규모 같은 나머지 조건은 `NOTE=`로 남긴다. 커밋 해시도 함께 적는다.

  ```bash
  NOTE="본 가동, app 3대, db·mid s4-g3, full, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh views-likes
  ```

- 수치는 k6와 Prometheus가 잰 값만 옮긴다. 다시 돌린 결과가 다르면 둘 다 남긴다.
- 조회 반영률: `views-total`을 시나리오 전에 한 번 잰다. 시나리오가 끝나고 2분 뒤(분 단위 버킷이 반영된 뒤)에 다시 잰다. 증가분을 결과의 `/episodes/{id} 200` 통과 수와 비교한다. 로컬 예행에서는 425건을 보내 425건이 반영됐다.
- 구매 정확성: 시나리오마다 `verify-purchases`를 돌린다. `none` 방식은 어긋나는 것이 정상이다. 로컬 예행에서 `none`으로 한 지갑에 100건을 동시에 보내자 잔액과 원장이 어긋난 회원이 나왔다.

## 장애 주입

`mixed`를 배경 부하로 돌리면서 주입한다. 결과는 [`docs/incidents/`](../docs/incidents/)에 템플릿 형식으로 쓴다.

| 주입 | `start` | `stop` |
|---|---|---|
| `cache-redis` | 캐시용 Redis 중지 | 다시 띄움 |
| `counter-redis` | 집계용 Redis 중지 | 다시 띄움 |
| `consumers` | 알림 소비 멈춤(메시지가 쌓인다) | 다시 시작(따라잡는 시간을 본다) |
| `push-delay` | 가짜 푸시 한 번에 `LATENCY_MS`(2000) | 정상 |
| `llm-delay` | 가짜 LLM 응답에 `LATENCY_MS`(5000) | 정상 |
| `llm-fail` | 가짜 LLM이 `FAILURE_RATE`(1) 비율로 503 | 정상 |
| `replica` | MySQL 복제본 중지 | 다시 띄움 |
| `primary-kill` | MySQL 원본을 SIGKILL(쓰기가 전부 실패한다) | 다시 띄우고 healthcheck까지 기다림 |
| `app-kill` | 앱 서버 하나(`APP`, 기본 2)를 SIGKILL. `APP=1`이면 worker | 다시 띄우고 healthcheck까지 기다림 |
| `counter-kill` | 집계용 Redis를 SIGKILL(디스크에 못 쓴 것을 잃는다) | 다시 띄움 |
| `counter-aof` | 집계용 Redis의 AOF 기록 끄기 | 다시 켜기 |
| `slow-app` | 앱 서버 하나(`APP`, 기본 3)의 CPU를 `CPUS`(0.3)개로 묶기 | 풀기 |
| `net-delay` | 서버(`TARGET`, 기본 db-1)가 내보내는 패킷을 `DELAY`(100ms) 늦추기 | 되돌리기 |
| `net-loss` | 서버(`TARGET`, 기본 db-1)가 내보내는 패킷을 `LOSS`(5%) 버리기 | 되돌리기 |
| `net-drop` | 앱 서버들에서 `TARGET`(db-2)의 `PORT`(3306)로 가는 패킷을 응답 없이 버리기 | 규칙 지우기 |
| `clock-skew` | 서버(`TARGET`, 기본 app-2)의 시계를 `SKEW`(3)초 앞당기고 시간 동기화 멈추기 | 되돌리고 동기화 켜기 |
| `pause-app` | 앱 서버 하나(`APP`, 기본 2)의 컨테이너 얼리기(docker pause) | 녹이기 |

```bash
loadtest/chaos.sh cache-redis start
```

```bash
loadtest/chaos.sh cache-redis stop
```

## 실행기로 계속 돌리기

PC 대신 edge-1이 실험을 명령한다. 계획을 넘긴 뒤에는 PC를 꺼도 된다. 근거는 [ADR 0016](../docs/adr/0016-실험-실행기를-edge-1에-둔다.md), 본 가동 절차는 [runbook.md](../docs/experiments/runbook.md)에 있다.

1. 서버를 배포한 뒤 한 번: edge-1에 배포용 키와 저장소 사본을 둔다.

   ```bash
   infra/deploy/runner.sh setup
   ```

2. 계획을 만든다. 시각은 KST, `--limit`은 A0의 한계 처리량이다. 시간표 요약이 화면에 나온다.

   ```bash
   python3 loadtest/plans/auto.py --start now --until "2026-11-28 13:30" --limit 2000 --a1-cycle none,ttl,lock,prewarm,edge --blocks "a3,a2,d1" --fill a2,a3 > /tmp/plan.txt
   ```

3. 돌리고, 보고, 가져온다.

   ```bash
   infra/deploy/runner.sh start /tmp/plan.txt
   ```

   ```bash
   infra/deploy/runner.sh status
   ```

   ```bash
   infra/deploy/runner.sh collect
   ```

4. 멈춘다. 끝내지 않은 장애 주입, 실험 SQL(F1 인덱스, H4 컬럼, H2 스레드), 바꾼 설정을 되돌린다.

   ```bash
   infra/deploy/runner.sh stop
   ```

- 실행기가 도는 동안 PC의 `deploy.sh`, `chaos.sh`, `run.sh`(조회용 명령 빼고)는 막힌다. `sql.sh`는 막지 않으니 조회만 한다.
- 계획 파일 명령은 `queue.sh` 첫 부분에 있다. 묶음마다 `reset`(기본값, 끝내지 않은 주입 정리)으로 시작한다. 배포는 그 역할이 쓰는 설정이 그대로면 건너뛴다.
- 앱을 다시 배포한 묶음은 측정 전에 90초 예열한다(`warmup`, 한계의 25%로 mixed). 막 뜬 JVM은 JIT 컴파일 전이라 높은 부하에서 실패한다. 배포를 건너뛰었으면 예열도 건너뛴다. 예열 결과는 메모가 "예열"로 남고 보고에서 뺀다.
- 묶음은 시작하기 전에 복제본이 밀린 변경을 다 적용할 때까지 기다린다(최대 30분, `sql/replica-caught-up.sql`). 앞 묶음의 쓰기로 복제가 밀린 채 시작하면 복제본에서 읽는 측정이 낡은 데이터를 본다.
- 정각 재현은 정각 20분 전에 준비해 정각에 공개한다(`--a1-every N`이면 N시간마다). 12분보다 늦으면 그 묶음을 건너뛴다. 끝나면 재현 회차를 '오늘 공개' 목록에서 뺀다(`sql/a1-cleanup.sql`).
- 알림 실험(D3, G2, G5, M3, E2)은 앞에서 쌓인 공개 이벤트를 건너뛴다(`run.sh skip-notifications`). 정각 재현이 남긴 이벤트가 그 실험의 공개분과 섞이지 않게 하기 위해서다.
- 진행은 edge-1의 `results/<시각>-queue.log`에 남고, `collect`가 PC의 `results/runner/`로 가져온다.

## 로컬 예행에서 확인한 것 (2026-11-23)

`infra/deploy/rehearsal`의 환경(소규모 데이터, 한 장비)에서 모든 시나리오와 주입을 작게 돌려 보았다. 스크립트가 도는지만 확인했다. 수치는 측정값이 아니라 `results/`에 남기지 않았다.

- k6 v2.4.0의 `experimental-prometheus-rw` 출력으로 시나리오·경로별 측정값이 Prometheus에 들어왔다.
- 7가지 주입의 시작과 종료가 동작했고, Grafana 주석 14개가 남았다.
