# 본 가동 절차 (PC 세션)

사용자 PC(WSL)에서 도는 Claude 세션이 본 가동(11/26 저녁 ~ 11/29 정오)에서 따르는 절차다. 클라우드 세션은 다음 날 실험의 도구를 만들고, 준비되면 이 문서에 그날의 절차를 더한 뒤 메시지로 알린다.

## 먼저 읽을 것

- [experiment-plan.md](../experiment-plan.md): 실험 40개와 시간표
- [README.md](README.md): 실험 보고 형식과 기록 규칙
- [pc-session-runbook.md](../rehearsal/pc-session-runbook.md): 실행 환경, 비밀 값 규칙, 서버 생성과 배포 순서, 반납 순서. 예행 절차지만 본 가동도 같다
- `loadtest/README.md`, `infra/deploy/README.md`

## 반드시 지킬 것

1. **비용**: plan의 `estimated_hourly_cost_krw`와 66시간 기준 예상 금액을 사용자에게 보여 주고 승인받은 뒤 apply한다. 계획은 서버 8대를 계속 켜는 것이라 시간당 1,511.2원, 66시간이면 약 99,700원이다.
2. **비밀 값**: 예행과 같다. `servers.env`, tfstate, tfplan, 토큰, 공인 IP, Tailscale IP는 출력하지도 보고하지도 않는다.
3. **저장소**: 커밋과 푸시를 하지 않는다. 고칠 것은 diff와 이유를 보고한다. 측정 원본(`loadtest/results/`)은 PC에 남기고, 보고에는 `.md`의 내용을 붙인다.
4. **수치를 꾸미지 않는다**: k6 결과와 Prometheus 값만 옮긴다. 다시 잰 값이 다르면 둘 다 보고한다.
5. **실험이 끝나면 되돌린다**:
   - 바꾼 설정(`servers.env`의 방식, `APP_ENV_*`)을 기본값으로 돌리고 `deploy.sh app`을 다시 실행한다.
   - 장애 주입은 `chaos.sh <주입> stop`으로 끝낸다.
   - 기본값: `CACHE_STRATEGY=prewarm`, `PURCHASE_LOCK=conditional`, `VIEW_COUNT_MODE=redis`, `APP_ENV_*` 없음, 앱 서버 3대.
6. **실험마다 보고한다**: 하나가 끝나면 바로 [README.md](README.md)의 형식으로 클라우드 세션에 보낸다. 가설은 시작 전에 보낸 문서(실험 계획)의 것을 쓴다.
7. **반납**: 11/29 12:00까지 `terraform destroy`. 늦어질 것 같으면 실험을 버리고 반납을 지킨다.

## 0. 준비 (11/26 18:00까지)

1. 최신 `main`을 받는다(예행과 같은 순서). 이 문서가 있는 커밋 이후여야 한다.
2. `infra/deploy/servers.env`를 본 가동 값으로 바꾼다.

   ```bash
   APP_SERVERS="10.10.1.11 10.10.1.12 10.10.1.13"
   LOAD_SERVER=true
   MYSQL_BUFFER_POOL=10G
   REDIS_CACHE_MAXMEMORY=2gb
   REDIS_COUNTER_MAXMEMORY=2gb
   NOTIFICATION_CONSUME=false
   ```

   핵심 3개는 알림 소비를 끈 채로 잰다(`docs/design.md` 10). 켜는 때는 아래 절차에 적었다.
3. `infra/terraform/terraform.tfvars`에서 `stage = "main"`, `load_test = true`. 사용자에게 `tag:serial` 인증 키를 새로 만들어 달라고 한다.

## 1일차, 목 11/26: 기반과 핵심

### 1-1. 서버 생성과 배포 (19:00 ~ 20:30)

[pc-session-runbook.md](../rehearsal/pc-session-runbook.md)의 순서와 같다. 다른 점만 적는다.

- 서버가 8대다: `edge-1 app-1 app-2 app-3 db-1 db-2 mid-1 load-1`. bootstrap 확인도 8대 모두 한다.
- 데이터는 기준 날짜를 11/26으로 넣는다. 11/26 ~ 11/28의 22:00(KST) 공개 회차가 공개 예정으로 남는다.

  ```bash
  time infra/deploy/load-data.sh full 2026-11-26
  ```

- 확인 끝에 지표 수집을 모든 서버에서 본다. 수집 대상이 16개 안팎이어야 한다(app 3, node 8 포함).

  ```bash
  NODE_HOSTS=all infra/deploy/check-monitoring.sh
  ```

- 마지막에 대상 ID를 뽑는다. `다음 공개`가 `2026-11-26T13:00:00Z`여야 한다.

  ```bash
  loadtest/run.sh ids
  ```

- 중간 보고(apply 완료, 배포 완료, 확인 완료)를 보낸다.

### 1-2. A0 한계 지점 (20:30 ~ 21:00)

기본 설정, 앱 서버 3대. 초당 200건에서 시작해 200건씩 12단계(약 14분) 올린다. 실패율이나 응답 시간이 기준을 넘으면 k6가 스스로 멈춘다.

```bash
NOTE="본 가동 1일차, app 3대, db·mid s4-g3, full, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh ramp STEPS=12
```

- 결과 `.md`에 단계별 표(목표, 처리량, 실패율, p50, p95, p99)와 단계별 서버 지표 표(서버별 CPU, 커넥션 풀 대기, MySQL 실행 중 스레드)가 나온다. 둘 다 보고에 붙인다.
- 끝까지 멈추지 않았으면(2,400건/초에서도 버텼으면) `START_RPS=2400`으로 한 번 더 돌린다.
- **한계 처리량**: 실패율 1% 미만이고 p95가 1초 미만인 마지막 단계의 처리량이다. 이 값을 아래에서 계속 쓰니 보고 첫 줄에 적는다.
- load-1의 CPU가 80%를 넘었으면 발생기가 먼저 한계에 닿은 것이다. 그 사실을 보고한다.

### 1-3. B1 앱 서버 수 (21:00 ~ 21:45)

앱 서버를 1대, 2대로 줄여 같은 `ramp`를 돌린다. 3대는 A0의 값을 쓴다. 입구(nginx)의 대상만 바꾸고 앱 컨테이너는 그대로 둔다.

```bash
sed -i 's/^APP_SERVERS=.*/APP_SERVERS="10.10.1.11"/' infra/deploy/servers.env && infra/deploy/deploy.sh edge
```

```bash
NOTE="B1, app 1대" loadtest/run.sh ramp STEPS=12
```

2대(`"10.10.1.11 10.10.1.12"`)로 한 번 더 한 뒤 3대로 되돌리고 `deploy.sh edge`를 실행한다. 21:45까지 못 끝내면 2대는 다음 날로 미룬다.

### 1-4. A1 정시 공개 ① `none` (21:45 ~ 22:15)

1. 21:45: `CACHE_STRATEGY=none`으로 바꾸고 `deploy.sh app`.
2. `loadtest/run.sh ids`로 다음 공개가 13:00Z(22:00 KST)인지 확인한다.
3. 21:55 안에 시작한다. 시나리오가 공개 1분 전까지 기다렸다가 돈다. `PEAK_RPS`는 A0의 한계 처리량을 쓴다. 이 값은 이후 모든 방식에서 같게 둔다.

   ```bash
   NOTE="A1 실제 공개 ①, none" loadtest/run.sh publish-spike PEAK_RPS=<A0 한계 처리량>
   ```

4. 보고에 `새 회차가 목록에 보이기까지`와 Grafana의 "MySQL 초당 질의", "카탈로그 캐시 (결과별)", "DB 커넥션 풀"을 공개 전후로 적는다.

### 1-5. A3 구매 (22:30 ~ 23:45)

`CACHE_STRATEGY=prewarm`으로 되돌린다. 차감 방식마다 아래를 한 묶음으로 돈다. 방식 순서는 `none` → `pessimistic` → `optimistic` → `conditional`이다.

1. `PURCHASE_LOCK=<방식>`으로 바꾸고 `deploy.sh app`
2. `loadtest/run.sh ids`. 잔액이 넉넉한 회원을 새로 뽑는다. 앞 방식이 쓴 지갑을 다시 쓰지 않기 위해서다
3. 모드 세 개를 차례로 돌리고, 하나 끝날 때마다 정합성을 점검한다.

   ```bash
   NOTE="A3, <방식>" loadtest/run.sh purchase MODE=realistic && loadtest/run.sh verify-purchases
   ```

   ```bash
   NOTE="A3, <방식>" loadtest/run.sh purchase MODE=contention && loadtest/run.sh verify-purchases
   ```

   ```bash
   NOTE="A3, <방식>" loadtest/run.sh purchase MODE=duplicate && loadtest/run.sh verify-purchases
   ```

- 보고: 모드별 k6 결과, `verify-purchases` 출력, Grafana의 "구매 (차감 방식·결과별)", "구매 재시도 (원인별)", "InnoDB 행 락 대기와 교착 상태".
- `none`은 잔액과 원장이 어긋나는 것이 정상이다. 어긋난 건수가 이 방식의 결과다.
- 끝나면 `PURCHASE_LOCK=conditional`로 되돌리고 `deploy.sh app`.

### 1-6. 백업과 밤 측정 (23:45 ~)

1. 1일차 백업을 받는다. 1 ~ 2분 걸린다.

   ```bash
   infra/deploy/backup.sh day1
   ```

2. E2 장시간 측정을 띄운다. 알림 소비를 켜고, 한계 처리량의 30%로 8시간 돌린다. load-1에서 혼자 도므로 PC를 꺼도 된다.

   ```bash
   loadtest/chaos.sh consumers stop
   ```

   ```bash
   NOTE="E2 장시간, 알림 켬" loadtest/run.sh start mixed RATE=<한계의 30%> DURATION=8h
   ```

3. 출력된 testid를 보고에 적는다. 아침에 결과를 가져온다.

   ```bash
   loadtest/run.sh collect <testid>
   ```

4. E2 보고에는 시작과 끝의 값을 적는다. Grafana의 "JVM 힙 사용량", "DB 커넥션 풀", "디스크 사용률 (/)", "Kafka 소비 지연"에서 본다. 8시간 동안 계속 오르기만 한 값이 있는지 본다.

## 2일차, 금 11/27: 핵심 마무리, 확장성, 정합성, 저장소 내부

낮(09:00 ~ 18:30)은 PC 세션이 혼자 진행한다. 실험마다 보고하고, 막히면 그 실험을 건너뛰고 다음으로 간다. 저녁(19:00 ~)은 사용자와 함께 한다.

### 2-0. 아침 (09:00 ~ 09:10)

1. E2 결과를 가져와 보고한다(1-6).
2. 핵심 측정을 위해 알림 소비를 끈다.

   ```bash
   loadtest/chaos.sh consumers start
   ```

### 2-1. A2 조회수 (09:10 ~ 10:20)

방식마다(`direct` → `redis` → `memory`) 아래를 한 묶음으로 한다. 부하는 초당 1,000건과, A0 한계 처리량의 80% 두 가지다.

1. `VIEW_COUNT_MODE=<방식>`, `deploy.sh app`
2. 조회수 합계를 잰다: `loadtest/run.sh views-total`
3. `NOTE="A2, <방식>" loadtest/run.sh views-likes RATE=1000`
4. 2분 기다린 뒤 다시 `views-total`. 늘어난 양을 결과의 `/episodes/{id} 200` 통과 수와 비교한다(반영률)
5. `RATE=<한계의 80%>`로 2 ~ 4를 한 번 더

보고에 Grafana의 "조회수 기록과 유실", "조회수 일괄 반영 (5분 합계)", "MySQL 초당 질의", "InnoDB 행 락 대기와 교착 상태"를 적는다. 끝나면 `VIEW_COUNT_MODE=redis`.

### 2-2. C2, C3 조회수 유실 (10:20 ~ 11:20)

`VIEW_COUNT_MODE=redis`, 부하는 초당 500건, 3분.

- **C2 배치 도중 worker 종료**:
  1. `views-total`
  2. `loadtest/run.sh start views-likes RATE=500 DURATION=3m`
  3. 1분 30초 뒤 `APP=1 loadtest/chaos.sh app-kill start`, 30초 뒤 `APP=1 loadtest/chaos.sh app-kill stop`
  4. `collect` 후 2분 기다려 `views-total`
  - 늘어난 양이 성공한 조회 수보다 적으면 잃은 것이고, 많으면 두 번 더한 것이다. 둘 다 보고한다.
- **C3 집계 Redis 강제 종료**:
  1. 같은 부하 중 1분 30초에 `loadtest/chaos.sh counter-kill start`, 10초 뒤 `stop`. 유실량을 잰다.
  2. `loadtest/chaos.sh counter-aof start`로 AOF를 끄고 1을 다시 한다.
  3. `loadtest/chaos.sh counter-aof stop`으로 되돌린다.
  - 두 경우의 유실량 차이가 AOF(1초마다 디스크에 기록)가 지킨 양이다.

### 2-3. B2, B3 풀과 스레드 (11:20 ~ 12:30)

A0과 같은 `ramp`를 설정만 바꿔 돌린다. 시간이 모자라면 `START_RPS`를 한계의 절반쯤으로 올려 앞 단계를 건너뛴다.

| 실험 | `servers.env` |
|---|---|
| B2 | `APP_ENV_DB_POOL_SIZE=10`, `APP_ENV_DB_REPLICA_POOL_SIZE=10` / 30(기본값, A0) / 100 |
| B3 | `APP_ENV_SPRING_THREADS_VIRTUAL_ENABLED=true` |

```bash
NOTE="B2, 풀 10" loadtest/run.sh ramp STEPS=12
```

보고에 단계별 표와 서버 지표 표(특히 커넥션 풀 대기, MySQL 실행 중 스레드)를 붙인다. 끝나면 `APP_ENV_*` 줄을 지우고 `deploy.sh app`.

### 2-4. 오후 (13:30 ~ 18:30)

SQL 실험은 `loadtest/sql.sh`로 한다. 파일과 쓰는 법은 `loadtest/sql/` 각 파일의 첫 줄에 있다.

**F1 인덱스 (40분)**
1. `loadtest/sql.sh db-1 f1-explain.sql` (기준)
2. `NOTE="F1 기준" loadtest/run.sh mixed RATE=<한계의 50%> DURATION=3m`
3. `loadtest/sql.sh db-1 f1-index.sql mode=INVISIBLE` → 1, 2를 다시 → `f1-index.sql mode=VISIBLE`
- 보고: 질의별 `actual time`과 읽은 행 수(`rows`), 끄기 전후 mixed의 경로별 p95(Grafana "응답 시간 p95 (경로별)").

**H5 버퍼 풀 (30분)**
1. `NOTE="H5 기준" loadtest/run.sh mixed RATE=<한계의 50%> DURATION=3m`, 앞뒤로 `loadtest/sql.sh db-2 --root h5-buffer-pool.sql`
2. db-1, db-2 모두 `h5-buffer-pool.sql bytes=268435456` → 1을 다시
3. 둘 다 `bytes=10737418240`으로 되돌린다
- 보고: 적중률(1 - reads / read_requests의 차이), mixed 결과, 디스크 읽기(Grafana).

**H4 부하 중 스키마 변경 (40분)**. 배경 부하: `loadtest/run.sh start purchase MODE=realistic RATE=100 DURATION=20m`
1. `h4-ddl.sql kind=instant` → `kind=cleanup`, `kind=inplace` → `cleanup`, `kind=copy` → `cleanup`. 각 실행 시간과 그동안 구매 p95, 복제 지연(`loadtest/repl-lag.sh 120`을 함께)
2. 메타데이터 락: `loadtest/sql.sh db-1 h4-mdl-holder.sql seconds=60 &` → 5초 뒤 `h4-ddl.sql kind=instant` → 10초 뒤 `sql.sh db-1 --root h4-locks.sql`로 기다리는 세션 수 확인 → 끝나면 `cleanup`
3. 2를 `lwt=3`으로 다시. ALTER가 3초 만에 포기하고 구매가 살아나는지 본다
- 보고: Grafana "구매 처리 시간", "MySQL 실행 중 스레드", k6의 구매 실패율 구간.

**C1 + H2 복제 지연 (40분)**. 쓰기 부하로 `VIEW_COUNT_MODE=direct`를 배포하고 `loadtest/run.sh start views-likes RATE=<한계의 80%> DURATION=15m`
1. `loadtest/run.sh write-read` 와 동시에 `loadtest/repl-lag.sh 120`
2. 복제 적용 스레드를 바꿔 1을 다시: `loadtest/sql.sh db-2 --root h2-replica-workers.sql workers=1`, `workers=8`, 마지막에 `workers=4`(기본값)
- 보고: 흐름별 `write_read_stale`, `write_read_visible_ms`, 복제 지연 분포. 끝나면 `VIEW_COUNT_MODE=redis`.

**S1 구매 전용 서버 (40분)**
1. 기준: `loadtest/run.sh start purchase MODE=contention RATE=4 DURATION=5m`와 함께 `loadtest/run.sh mixed RATE=<한계의 60%> DURATION=4m`
2. `PURCHASE_SERVERS="10.10.1.13"`, `deploy.sh edge` → 1을 다시 → `PURCHASE_SERVERS` 지우고 `deploy.sh edge`
- 보고: 두 경우의 mixed 경로별 p95(구매 아닌 경로), 구매 처리량.

**H6 입구 캐시 (25분)**: `NGINX_MICROCACHE=1s`, `deploy.sh edge` → `mixed RATE=<한계>` 3분 → 끄고 같은 부하. 정시 공개에서의 비교는 밤 자동 측정이 한다.
- 보고: 처리량, p95, 앱 서버 CPU, 응답 헤더 `X-Cache-Status`의 HIT 비율(아래 명령).

  ```bash
  ssh load-1 "for i in \$(seq 50); do curl -s -o /dev/null -D - http://10.10.0.11/updates/today | grep -i x-cache-status; done | sort | uniq -c"
  ```

**M4 느린 서버 (30분)**
1. `APP=3 CPUS=0.3 loadtest/chaos.sh slow-app start`
2. `mixed RATE=<한계의 60%> DURATION=3m`
3. `NGINX_LB=least_conn`, `deploy.sh edge` → 2를 다시 → `NGINX_LB` 지우고 `deploy.sh edge`
4. `loadtest/chaos.sh slow-app stop`
- 보고: 두 분배 방식의 전체 p99, 서버별 처리량(Grafana "초당 요청 수").

### 2-5. 저녁 (19:00 ~ 21:40, 사용자와 함께)

배경 부하는 모두 `loadtest/run.sh start mixed RATE=<한계의 50%> DURATION=10m`. 2분 뒤 주입, 3분 뒤 되돌린다. 기록은 `docs/incidents/` 형식으로 보고한다.

| 실험 | 주입 |
|---|---|
| D1 | `loadtest/chaos.sh cache-redis start` / `stop` |
| D2 | `loadtest/chaos.sh counter-redis start` / `stop`. 앞뒤로 `views-total` |
| D4 | `llm-delay start`(LATENCY_MS=5000) 3분 → `stop` → `llm-fail start` 3분 → `stop`. 댓글 작성 p95와 서킷 상태, PENDING 적체 |
| B4 | 앱 3대의 한계의 2배로 `mixed` 3분. 그다음 `NGINX_RATE_LIMIT=<한계>`, `deploy.sh edge`로 같은 부하 → 끄고 `deploy.sh edge` |

### 2-6. A1 정시 공개 ② `prewarm` (21:45 ~ 22:15)

1-4와 같다. `CACHE_STRATEGY=prewarm`(기본값)으로 같은 `PEAK_RPS`.

### 2-7. D3, G2 알림 (22:15 ~ 23:40)

22:00 공개로 알림 이벤트가 Kafka에 쌓여 있다(소비를 꺼 두었으므로).

1. **D3**: `loadtest/chaos.sh consumers stop`으로 소비를 켜고, 다 따라잡을 때까지의 시간을 잰다(Grafana "Kafka 소비 지연", "알림 적재와 푸시"). 다 따라잡으면 적재된 알림 수가 구독자 수와 같은지 본다. 중복으로 걸러진 횟수는 Grafana의 `notification_duplicate_skipped_total`이다.

   ```bash
   loadtest/sql.sh db-1 d3-notifications.sql at='2026-11-27 13:00:00'
   ```

   소비자 수를 늘린 비교: `APP_ENV_APP_NOTIFICATION_SENDER_CONCURRENCY=6`, `deploy.sh app` 후 밤 공개분에서 다시 본다.
2. **G2**: `PUSH`를 느리게 한 채 소비를 다시 시작한다. 소비자가 그룹에서 쫓겨나 같은 메시지를 다시 받는지 본다.
   1. `loadtest/chaos.sh consumers start` → `schedule-publish COUNT=100` 후 다음 정각까지 기다려 이벤트를 쌓는다
   2. `LATENCY_MS=2000 loadtest/chaos.sh push-delay start` → `consumers stop`
   3. 10분 동안 Grafana "Kafka 소비 지연"과 앱 로그의 재조정(`Revoking`, `rebalance`)을 본다
   4. `APP_ENV_SPRING_KAFKA_CONSUMER_MAXPOLLRECORDS=50`, `deploy.sh app` 후 다시 본다
   5. `push-delay stop`, `APP_ENV_*` 지우고 `deploy.sh app`

### 2-8. 밤 자동 측정 (23:40 ~ 09:00)

PC를 켜 둘 수 있을 때만 한다. 아니면 E2처럼 `run.sh start mixed`만 띄운다.

```bash
python3 loadtest/plans/night.py --start 14 --hours 9 --peak <A0 한계 처리량> > /tmp/night2.txt
```

```bash
loadtest/queue.sh /tmp/night2.txt
```

- 첫 준비가 14:40Z(23:40 KST)이고 마지막 공개가 23:00Z(08:00 KST)다. 한 시간에 A2 하나, A3 하나, A1 하나를 돈다.
- 진행은 `loadtest/results/*-queue.log`. 아침에 큐가 끝났는지 보고, 그 밤의 결과 파일 목록과 함께 보고한다.
- 하루 끝 백업: `infra/deploy/backup.sh day2`

## 3일차 이후

3차 도구(복제본 장애 대응, 무중단 배포, 네트워크·시계 주입, worker 2대, Kafka 3대, RabbitMQ)가 병합되면 클라우드 세션이 3일차 절차를 더하고 메시지로 알린다.

## 매일 끝에

- `infra/deploy/backup.sh day<N>`
- 그날의 실험 보고를 모두 보냈는지 확인한다.
- 다음 날 시작 시각과 PC를 켜 둘지 사용자에게 확인한다.
