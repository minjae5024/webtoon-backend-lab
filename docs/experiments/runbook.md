# 본 가동 절차 (PC 세션)

사용자 PC(WSL)에서 도는 Claude 세션이 본 가동(11/26 10:00 ~ 11/29 12:00)에서 따르는 절차다. 도구는 모두 `main`에 있다. 시간표는 [experiment-plan.md](../experiment-plan.md) 4에 있고, 이 문서는 실험마다 실행할 명령과 보고할 값을 적는다.

## 먼저 읽을 것

- [experiment-plan.md](../experiment-plan.md): 실험 40개와 시간표
- [README.md](README.md): 실험 보고 형식과 기록 규칙
- [pc-session-runbook.md](../rehearsal/pc-session-runbook.md): 실행 환경, 비밀 값 규칙, 서버 생성과 배포 순서, 반납 순서. 예행 절차지만 본 가동도 같다
- `loadtest/README.md`, `infra/deploy/README.md`

## 반드시 지킬 것

0. **사용자가 있을 때만 진행한다.** 노트북을 켜 둔 채 혼자 실험하지 않는다. 사용자가 자리를 뜨면 돌고 있는 측정이 끝나는 대로 멈추고, 바꾼 설정을 기본값으로 되돌린다. 밤에 도는 것은 서버에서 혼자 도는 E2(1-12)뿐이다.
1. **비용**: plan의 `estimated_hourly_cost_krw`와 74시간 기준 예상 금액을 사용자에게 보여 주고 승인받은 뒤 apply한다. 계획은 서버 8대를 계속 켜는 것이라 시간당 1,511.2원, 74시간이면 약 111,800원이다.
2. **비밀 값**: 예행과 같다. `servers.env`, tfstate, tfplan, 토큰, 공인 IP, Tailscale IP는 출력하지도 보고하지도 않는다.
3. **저장소**: 커밋과 푸시를 하지 않는다. 고칠 것은 diff와 이유를 보고한다. 측정 원본(`loadtest/results/`)은 PC에 남기고, 보고에는 `.md`의 내용을 붙인다.
4. **수치를 꾸미지 않는다**: k6 결과와 Prometheus 값만 옮긴다. 다시 잰 값이 다르면 둘 다 보고한다.
5. **실험이 끝나면 되돌린다**:
   - 바꾼 설정(`servers.env`의 방식, `APP_ENV_*`)을 기본값으로 돌리고 `deploy.sh app`을 다시 실행한다.
   - 장애 주입은 `chaos.sh <주입> stop`으로 끝낸다.
   - 기본값: `CACHE_STRATEGY=prewarm`, `PURCHASE_LOCK=conditional`, `VIEW_COUNT_MODE=redis`, `APP_ENV_*` 없음, 앱 서버 3대.
6. **실험마다 보고한다**: 하나가 끝나면 바로 [README.md](README.md)의 형식으로 클라우드 세션에 보낸다. 가설은 시작 전에 보낸 문서(실험 계획)의 것을 쓴다.
7. **반납**: 11/29 12:00까지 `terraform destroy`. 11:00에는 무엇을 하고 있든 반납을 시작한다.
8. **시간이 밀리면** 계획 4의 "밀릴 때" 순서대로 버린다. 버린 실험과 이유를 보고한다.
9. **`<한계 처리량>`**: 절차의 `RATE=<한계의 N%>`, `PEAK_RPS=<A0 한계 처리량>`은 1-2에서 찾은 값으로 바꿔 넣는다.

## 0. 준비 (11/26 09:30까지)

1. 최신 `main`을 받는다(예행과 같은 순서). 이 문서가 있는 커밋 이후여야 한다.
   - `infra/deploy/gen-secrets.sh`를 다시 실행한다. 나중에 더한 비밀번호(`RABBITMQ_PASSWORD`)가 `servers.env`에 채워진다. 없으면 `deploy.sh mid`가 멈춘다.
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

## 1일차, 목 11/26: 기반, 핵심, 저장소 장애

10:00에 시작한다. 사용자가 자리를 비우는 동안은 멈추고, 돌아오면 다음 절부터 이어 간다. 자리를 뜨기 전에는 1-12(백업과 밤 측정)를 하고 간다.

### 1-1. 서버 생성과 배포 (10:00 ~ 11:30)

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

### 1-2. A0 한계 지점 (11:30 ~ 12:00)

기본 설정, 앱 서버 3대. 초당 200건에서 시작해 200건씩 12단계(약 14분) 올린다. 실패율이나 응답 시간이 기준을 넘으면 k6가 스스로 멈춘다.

```bash
NOTE="본 가동 1일차, app 3대, db·mid s4-g3, full, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh ramp STEPS=12
```

- 결과 `.md`에 단계별 표(목표, 처리량, 실패율, p50, p95, p99)와 단계별 서버 지표 표(서버별 CPU, 커넥션 풀 대기, MySQL 실행 중 스레드)가 나온다. 둘 다 보고에 붙인다.
- 끝까지 멈추지 않았으면(2,400건/초에서도 버텼으면) `START_RPS=2400`으로 한 번 더 돌린다.
- **한계 처리량**: 실패율 1% 미만이고 p95가 1초 미만인 마지막 단계의 처리량이다. 이 값을 아래에서 계속 쓰니 보고 첫 줄에 적는다.
- load-1의 CPU가 80%를 넘었으면 발생기가 먼저 한계에 닿은 것이다. 그 사실을 보고한다.

### 1-3. B1 앱 서버 수 (12:00 ~ 12:40)

앱 서버를 1대, 2대로 줄여 같은 `ramp`를 돌린다. 3대는 A0의 값을 쓴다. 입구(nginx)의 대상만 바꾸고 앱 컨테이너는 그대로 둔다.

```bash
sed -i 's/^APP_SERVERS=.*/APP_SERVERS="10.10.1.11"/' infra/deploy/servers.env && infra/deploy/deploy.sh edge
```

```bash
NOTE="B1, app 1대" loadtest/run.sh ramp STEPS=12
```

2대(`"10.10.1.11 10.10.1.12"`)로 한 번 더 한 뒤 3대로 되돌리고 `deploy.sh edge`를 실행한다. 12:40까지 못 끝내면 2대는 저녁으로 미룬다.

### 1-4. A3 구매 (13:20 ~ 14:35)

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

### 1-5. A1 정각 재현 `none` (14:40 ~ 15:05), `ttl` (16:40 ~ 17:05)

방식 넷을 같은 조건으로 비교하려고, 22:00 실제 공개 말고도 정각 공개를 재현해 잰다. 재현은 공개 회차를 101개로 맞춘다(full 데이터의 금요일 22:00 공개가 101개다). 정각 20분 전에 시작한다.

1. `CACHE_STRATEGY=<방식>`, `deploy.sh app`
2. 다음 정각에 공개할 회차를 등록하고 대상 ID를 다시 뽑는다. 출력의 다음 공개가 그 정각이어야 한다

   ```bash
   loadtest/run.sh schedule-publish COUNT=101
   ```

3. `PEAK_RPS`는 A0의 한계 처리량을 쓴다. 이 값은 이후 모든 방식과 실제 공개에서 같게 둔다

   ```bash
   NOTE="A1 정각 재현, <방식>" loadtest/run.sh publish-spike PEAK_RPS=<A0 한계 처리량>
   ```

4. 끝나면 `CACHE_STRATEGY=prewarm`, `deploy.sh app`

보고: `새 회차가 목록에 보이기까지`, Grafana의 "MySQL 초당 질의", "카탈로그 캐시 (결과별)", "DB 커넥션 풀"을 공개 전후로. 남은 두 방식(`lock`, `prewarm`)은 3-8에서 재현한다.

### 1-6. A2 조회수 (15:05 ~ 15:50)

방식마다(`direct` → `redis` → `memory`) 아래를 한 묶음으로 한다. 부하는 초당 1,000건과, A0 한계 처리량의 80% 두 가지다.

1. `VIEW_COUNT_MODE=<방식>`, `deploy.sh app`
2. 조회수 합계를 잰다: `loadtest/run.sh views-total`
3. `NOTE="A2, <방식>" loadtest/run.sh views-likes RATE=1000 DURATION=2m`
4. 2분 기다린 뒤 다시 `views-total`. 늘어난 양을 결과의 `/episodes/{id} 200` 통과 수와 비교한다(반영률)
5. `RATE=<한계의 80%>`로 2 ~ 4를 한 번 더

보고에 Grafana의 "조회수 기록과 유실", "조회수 일괄 반영 (5분 합계)", "MySQL 초당 질의", "InnoDB 행 락 대기와 교착 상태"를 적는다. 끝나면 `VIEW_COUNT_MODE=redis`, `deploy.sh app`.

### 1-7. D1, D2 Redis 중지 (15:50 ~ 16:40)

배경 부하를 띄우고 2분 뒤 주입, 3분 뒤 되돌린다. 보고는 `docs/incidents/TEMPLATE.md`의 항목(가설, 관측, 원인)에 맞춘다.

```bash
NOTE="D1 배경" loadtest/run.sh start mixed RATE=<한계의 50%> DURATION=8m
```

| 실험 | 주입 | 볼 것 |
|---|---|---|
| D1 | `loadtest/chaos.sh cache-redis start` → 3분 → `stop` | 응답 시간, 오류율, "MySQL 초당 질의", 되돌린 뒤 정상으로 돌아오는 시간 |
| D2 | `loadtest/chaos.sh counter-redis start` → 3분 → `stop`. 앞뒤로 `views-total` | 회차 조회 성공률, 잃은 조회수 |

### 1-8. D4 LLM 지연과 실패 (17:05 ~ 17:35)

같은 배경 부하(8분)에서 한다.

1. `LATENCY_MS=5000 loadtest/chaos.sh llm-delay start` → 3분 → `stop`
2. `loadtest/chaos.sh llm-fail start` → 3분 → `stop`

보고: 댓글 작성(`POST /episodes/{id}/comments`)의 p95와 실패율, "판별 서킷 브레이커 상태", "댓글 판별 호출 결과", 되돌린 뒤 PENDING이 해소되는 시간.

### 1-9. F1 인덱스 (17:35 ~ 18:05)

1. `loadtest/sql.sh db-1 f1-explain.sql` (기준)
2. `loadtest/sql.sh db-1 f1-index.sql mode=INVISIBLE`
3. `loadtest/sql.sh db-1 f1-explain.sql` (끈 뒤)
4. `NOTE="F1, 인덱스 끔" loadtest/run.sh mixed RATE=<한계의 50%> DURATION=2m`
5. `loadtest/sql.sh db-1 f1-index.sql mode=VISIBLE`. 끝나면 반드시 되돌린다(다른 측정에 영향을 준다)

보고: 질의별 `actual time`과 읽은 행 수(`rows`)의 전후, 4번의 경로별 p95(A0의 같은 부하 단계와 비교).

### 1-10. 저녁, 자리에 있는 동안

아래 "가능하면 하는 실험"에서 순서대로 고른다. 정각 공개를 쓰는 실험(H6, M2)은 20분 전에 시작한다.

### 1-11. A1 실제 공개 ① `none` (21:45 ~ 22:15, 자리에 있을 때만)

1. 21:45: `CACHE_STRATEGY=none`으로 바꾸고 `deploy.sh app`. 자리에 없으면 건너뛴다. 실제 공개 측정은 2일차(②)와 3일차(③)에도 있다.
2. `loadtest/run.sh ids`로 다음 공개가 13:00Z(22:00 KST)인지 확인한다.
3. 21:55 안에 시작한다. 시나리오가 공개 1분 전까지 기다렸다가 돈다. `PEAK_RPS`는 1-5와 같은 값이다.

   ```bash
   NOTE="A1 실제 공개 ①, none" loadtest/run.sh publish-spike PEAK_RPS=<A0 한계 처리량>
   ```

4. 보고에 `새 회차가 목록에 보이기까지`와 Grafana의 "MySQL 초당 질의", "카탈로그 캐시 (결과별)", "DB 커넥션 풀"을 공개 전후로 적는다.
5. 끝나면 `CACHE_STRATEGY=prewarm`, `deploy.sh app`

### 1-12. 백업과 밤 측정 (자리를 뜨기 전)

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

## 2일차, 금 11/27: 정합성과 알림

사용자가 있는 저녁(19:00 ~)에 한다. 낮에 사용자가 시간이 나면 "가능하면 하는 실험"에서 골라 한다.

### 2-0. E2 수집 (19:00 ~ 19:10)

1. E2 결과를 가져와 보고한다(1-12).
2. 핵심 측정을 위해 알림 소비를 멈춘다.

   ```bash
   loadtest/chaos.sh consumers start
   ```

### 2-1. C1 복제 지연과 쓴 직후 읽기 (19:10 ~ 19:50)

1. 기준(쓰기 부하 없음): 아래 둘을 함께 돌린다

   ```bash
   loadtest/run.sh write-read
   ```

   ```bash
   loadtest/repl-lag.sh 120
   ```

2. 쓰기 부하를 건다: `VIEW_COUNT_MODE=direct`, `deploy.sh app` → `loadtest/run.sh start views-likes RATE=<한계의 80%> DURATION=10m`
3. 1을 다시 한다
4. `VIEW_COUNT_MODE=redis`, `deploy.sh app`

보고: 흐름별(`purchase`, `comment`) `write_read_stale`과 `write_read_visible_ms`, 복제 지연 분포(p50, p95, p99, 최대), Grafana "복제 지연". 가설은 "구매는 원본에서 확인하므로 0%, 댓글은 복제가 늦으면 안 보인다"다.

### 2-2. 가능하면 하는 실험 (19:50 ~ 21:40)

아래 "가능하면 하는 실험"에서 순서대로 고른다. 21:40에는 멈추고 설정을 기본값으로 되돌린다.

### 2-3. A1 실제 공개 ② `prewarm` (21:45 ~ 22:15)

1-11과 같다. `CACHE_STRATEGY=prewarm`(기본값), 같은 `PEAK_RPS`. 알림 소비는 멈춘 채로 둔다.

### 2-4. D3 알림 따라잡기 (22:15 ~ 23:00)

22:00 공개의 이벤트가 Kafka에 쌓여 있다.

1. 소비를 켜고 시각을 적는다: `loadtest/chaos.sh consumers stop`
2. Grafana "Kafka 소비 지연 (그룹·토픽별)"이 0이 될 때까지의 시간, "알림 적재와 푸시"의 처리량을 본다
3. 적재된 알림 수가 구독자 수와 같은지 본다. `first_at`과 `last_at`의 차이가 발송에 걸린 시간이다

   ```bash
   loadtest/sql.sh db-1 d3-notifications.sql at='2026-11-27 13:00:00'
   ```

4. 소비자 수를 늘려 다시 잰다: `APP_ENV_APP_NOTIFICATION_SENDER_CONCURRENCY=6`, `NOTIFICATION_CONSUME=true`로 `deploy.sh app` → `loadtest/chaos.sh consumers start` → 새 공개분을 만든다 → 1분 30초 뒤 `consumers stop` → 2, 3을 다시(`at`은 아래 출력의 `publish_at`)

   ```bash
   loadtest/sql.sh db-1 publish-now.sql count=100
   ```

5. 끝나면 `APP_ENV_*`를 지우고 `NOTIFICATION_CONSUME=false`로 `deploy.sh app`

보고: 두 경우의 발송 시간, 적재 수와 기대 수, 중복으로 걸러진 수(`notification_duplicate_skipped_total`).

### 2-5. 백업 (23:00 ~ 23:10)

```bash
infra/deploy/backup.sh day2
```

## 3일차, 토 11/28: 장애, 다중 서버, 메시지 브로커

배경 부하는 따로 적지 않으면 `loadtest/run.sh start mixed RATE=<한계의 50%> DURATION=8m`이다. 시작할 때 알림 소비는 멈춘 상태다.

### 3-1. D5 복제본 중지, 수정 전후 (09:00 ~ 09:50)

1. **수정 전**: 배경 부하 → 2분 뒤 `loadtest/chaos.sh replica start` → 3분 → `stop`
   - 가설: 읽기가 원본으로 넘어가지 않는다. 커넥션 풀의 대기 한도(30초) 동안 묶이고, 입구는 10초에 504를 돌려준다. 요청 스레드가 마르면 쓰기까지 멈춘다.
2. **수정 후**: `servers.env`에 아래를 넣고 `deploy.sh app` → 1을 다시

   ```bash
   APP_ENV_DB_REPLICA_FALLBACK=true
   APP_ENV_DB_REPLICA_CONNECTION_TIMEOUT=1000
   ```

보고: 두 경우의 실패 건수와 실패가 이어진 시간, 읽기와 쓰기 경로의 p95, "DB 커넥션 풀"의 대기 수, 원본의 "MySQL 초당 질의"와 CPU, 수정 후의 `datasource_replica_fallback_total`(Grafana Explore), 복제본을 살린 뒤 읽기가 복제본으로 돌아오는 시간. 3-3이 이 설정을 이어 쓴다. 지우지 않는다.

### 3-2. D6 앱 서버 강제 종료 (09:50 ~ 10:10)

배경 부하 → 2분 뒤 `APP=2 loadtest/chaos.sh app-kill start` → 1분 → `APP=2 loadtest/chaos.sh app-kill stop`

보고: 실패 건수와 경로(GET과 POST를 나눠), 입구가 죽은 서버를 빼는 데 걸린 시간(nginx 로그의 502, `{service="nginx"} |= " 502 "`), 다시 넣은 뒤 서버별 "초당 요청 수".

### 3-3. M1 네트워크 장애 (10:10 ~ 11:10)

처음 쓰는 주입이라 먼저 확인한다. 지연이 100ms쯤 늘어야 한다. 늘지 않으면 `net-delay`, `net-loss`는 건너뛰고 보고한다.

```bash
TARGET=db-1 loadtest/chaos.sh net-delay start && ssh app-1 ping -c 3 10.10.1.21; TARGET=db-1 loadtest/chaos.sh net-delay stop
```

실험마다 배경 부하(5분) → 1분 뒤 주입 → 2분 → 되돌린다.

| 순서 | 주입 | 앱 설정 |
|---|---|---|
| a | `TARGET=db-1 DELAY=100ms loadtest/chaos.sh net-delay` | 3-1의 설정 |
| b | `TARGET=db-1 LOSS=5% loadtest/chaos.sh net-loss` | 3-1의 설정 |
| c1 | `TARGET=db-2 PORT=3306 loadtest/chaos.sh net-drop` | `APP_ENV_*`를 모두 지운 기본 설정 |
| c2 | 같은 주입 | 3-1의 설정(넘기기 켬) |
| c3 | 같은 주입 | 3-1의 설정 + `APP_ENV_DB_URL_EXTRA="&connectTimeout=1000&socketTimeout=3000"` |

보고: 실험마다 실패 건수, p95와 p99, "DB 커넥션 풀"의 사용 중·대기 수, 되돌린 뒤에도 묶여 있는 요청이 있는지. 3-1(프로세스 중지, 연결을 바로 거부)과 c1 ~ c3(응답 없음)을 나란히 적는다. 가설은 "c1은 전부 묶인다. c2는 새 커넥션만 넘어가고, 이미 풀에 있던 커넥션을 쥔 요청은 묶인다. c3은 3초 안에 풀린다"다. 끝나면 `APP_ENV_*`를 모두 지우고 `deploy.sh app`.

### 3-4. M3 worker 2대 (11:10 ~ 12:10)

1. `WORKER_SERVERS="10.10.1.11 10.10.1.12"`, `NOTIFICATION_CONSUME=true`로 `deploy.sh app`. 출력에 `app-1 (worker)`, `app-2 (worker)`가 보여야 한다
2. **알림**: `loadtest/sql.sh db-1 publish-now.sql count=20` → 2분 뒤 `d3-notifications.sql at='<publish_at>'`. 적재 수가 기대 수와 같은지, Grafana "회차 공개와 아웃박스 릴레이"에서 공개와 릴레이가 20건씩인지 본다
3. **조회수**: `views-total` → `loadtest/run.sh views-likes RATE=500 DURATION=2m` → 2분 뒤 `views-total`. 늘어난 양이 성공한 조회 수와 같은지 본다(두 worker가 같은 버킷을 두 번 더하면 더 많다)
4. **한 대 종료**: `APP=1 loadtest/chaos.sh app-kill start` → `publish-now.sql count=20` → 2분 뒤 적재 수 → `APP=1 loadtest/chaos.sh app-kill stop`. app-2가 이어받아 적재했는지, 걸린 시간을 본다
5. `WORKER_SERVERS`를 지우고 `NOTIFICATION_CONSUME=false`로 `deploy.sh app`

보고: 2 ~ 4의 수치, 로그에서 본 중복 실행 흔적(`{role="app"} |= "published"`를 서버별로). 가짜 판별 서버는 app-1에만 있어 4번 동안 댓글 판별은 실패한다. 그것은 이 실험의 결과가 아니다.

### 3-5. E1 부하 중 배포 (13:10 ~ 14:00)

배경 부하(`DURATION=5m`)를 띄우고 1분 뒤 배포한다. 세 가지를 차례로 한다.

| 순서 | `servers.env` | 명령 |
|---|---|---|
| a 즉시 종료 | `APP_ENV_SERVER_SHUTDOWN=immediate` | `FORCE_RECREATE=true infra/deploy/deploy.sh app` 을 두 번(첫 번째가 설정을 넣고, 두 번째를 잰다) |
| b 종료 대기(기본값) | 위 줄을 지운다 | 같은 명령 두 번 |
| c 입구에서 빼고 배포 | - | `DRAIN=true FORCE_RECREATE=true infra/deploy/deploy.sh app` |

보고: 잰 배포 구간의 실패 건수(GET과 POST를 나눠), nginx 로그의 502·504 수, 배포에 걸린 시간. 가설은 "a와 b는 POST가 실패한다(입구는 실패한 POST를 다른 서버로 다시 보내지 않는다). c는 0건"이다.

### 3-6. G1 Kafka 3대 (14:00 ~ 15:30)

1. `terraform.tfvars`에 `kafka_cluster = true`를 넣고 plan을 보여 준다. 서버 3대가 늘고 시간당 1,870.6원이 된다. 승인받고 apply
2. `terraform output -raw ssh_config`로 `~/.ssh/config`를 다시 맞춘다(`use-tailscale-ip.sh`도 다시). kafka-1 ~ 3의 `bootstrap done`을 확인한다
3. `servers.env`의 `KAFKA_CLUSTER=true` → `infra/deploy/deploy.sh kafka-cluster` → `deploy.sh edge` → `deploy.sh agent`
4. 측정. 각각 두 번씩 한다

   ```bash
   loadtest/kafka-g1.sh all 600000 20000 15
   ```

   ```bash
   loadtest/kafka-g1.sh 1 600000 20000 15
   ```

5. `KAFKA_CLUSTER=false`, `terraform.tfvars`의 `kafka_cluster = false` → plan(3대 삭제) 승인 → apply → `deploy.sh edge`, `deploy.sh agent`, ssh 설정 정리

보고: acks별 확인받은 수, 유실, 중복, 확인이 끊긴 가장 긴 시간, 새 리더 확인까지의 시간(네 번 모두). 앱이 쓰는 mid-1의 Kafka는 건드리지 않는다.

### 3-7. G5 Kafka와 RabbitMQ (15:30 ~ 17:30)

한 번의 측정은 이렇게 한다. 소비자를 멈춘 채 공개분을 만들고, 켠 뒤 다 적재될 때까지를 잰다.

1. `loadtest/chaos.sh consumers start` (멈춤)
2. `loadtest/sql.sh db-1 publish-now.sql count=100` → 출력의 `publish_at`과 `expected_notifications`를 적는다
3. 1분 30초 뒤 `loadtest/chaos.sh consumers stop` (시작)
4. `loadtest/sql.sh db-1 d3-notifications.sql at='<publish_at>'`를 `delivered`가 기대 수와 같아질 때까지 본다. `last_at - first_at`이 발송에 걸린 시간이다

| 순서 | `servers.env` (바꾸고 `NOTIFICATION_CONSUME=true`로 `deploy.sh app`) |
|---|---|
| a | `NOTIFICATION_SEND_BROKER=kafka`, 소비자 3 (기본값) |
| b | kafka, `APP_ENV_APP_NOTIFICATION_SENDER_CONCURRENCY=6` |
| c | kafka, 소비자 12 (파티션이 6개라 6과 같을 것으로 본다) |
| d | `NOTIFICATION_SEND_BROKER=rabbitmq`, 소비자 3 |
| e | rabbitmq, 소비자 6 |
| f | rabbitmq, 소비자 12 |
| g | rabbitmq, 소비자 6, `APP_ENV_SPRING_RABBITMQ_LISTENER_SIMPLE_PREFETCH=1` |

시간이 남으면 a와 d에서 발송 도중 `APP=1 loadtest/chaos.sh app-kill start` → 30초 → `stop`을 넣고, 끝까지 적재되는지와 다시 처리한 양(`notification_duplicate_skipped_total`)을 본다.

보고: 순서마다 기대 수, 적재 수, 발송 시간, 초당 적재 수, Grafana "Kafka 소비 지연"·"RabbitMQ 큐 (실험 G5)"·"알림 적재와 푸시", mid-1과 app-1의 CPU. 끝나면 `NOTIFICATION_SEND_BROKER=kafka`, `APP_ENV_*` 삭제, `NOTIFICATION_CONSUME=false`로 `deploy.sh app`.

### 3-8. A1 정각 재현 `lock` (17:35 ~ 18:05), `prewarm` (19:40 ~ 20:05)

1-5와 같다(`COUNT=101`, 같은 `PEAK_RPS`). 이로써 방식 넷이 모두 같은 조건의 재현 측정을 하나씩 갖는다. 실제 공개(22:00)는 1-11, 2-3, 3-9다.

### 3-9. A1 실제 공개 ③ `prewarm`, 알림 켬 (21:45 ~ 22:15)

`NOTIFICATION_CONSUME=true`로 `deploy.sh app`을 한 뒤 1-11과 같이 한다. 공개 직후 알림 발송이 함께 도는 동안의 응답 시간을 2-3(알림 끔)과 비교한다. 끝나면 `NOTIFICATION_CONSUME=false`.

### 3-10. 백업 (23:30 ~ 23:40)

```bash
infra/deploy/backup.sh day3
```

## 4일차, 일 11/29: 원본 장애와 반납

**11:00에는 무엇을 하고 있든 반납을 시작한다.** D7은 10:00까지 시작하지 못하면 하지 않는다.

### 4-1. 백업 (08:00 ~ 08:30)

D7은 되돌릴 수 없으므로 먼저 받는다. 로그까지 받는다.

```bash
LOGS=true infra/deploy/backup.sh before-d7
```

### 4-2. H1 비동기와 반동기 복제 (08:30 ~ 09:15)

부하와 알림 소비를 멈춘 상태에서 한다. 원본이 죽었다 살아나므로 그동안 앱의 쓰기는 실패한다.

1. 비동기(지금 상태): `loadtest/mysql-h1.sh 16 20`
2. 반동기를 켠다. 복제본을 먼저 켠다

   ```bash
   loadtest/sql.sh db-2 --root h1-semisync.sql side=replica mode=on
   ```

   ```bash
   loadtest/sql.sh db-1 --root h1-semisync.sql side=source mode=on
   ```

3. `loadtest/mysql-h1.sh 16 20`. 첫 줄의 "원본의 반동기 상태"가 ON인지 본다
4. 시간이 되면 1과 3을 한 번씩 더 한다. 원본이 다시 뜨면 반동기는 꺼지므로 3 전에 2를 다시 한다
5. 끈다: `side=source mode=off`, `side=replica mode=off`

보고: 두 방식의 초당 성공 행 수(쓰기 비용), "성공을 받았는데 복제본에 없는 행"(원본이 죽은 직후와 돌아온 뒤), "성공을 못 받았는데 복제본에 있는 행".

### 4-3. D7 원본 장애와 승격 (09:15 ~ 10:45)

1. 배경 부하: `NOTE="D7" loadtest/run.sh start mixed RATE=<한계의 30%> DURATION=12m`
2. 2분 뒤 원본을 죽인다. 시각이 `chaos.log`와 Grafana에 남는다

   ```bash
   loadtest/chaos.sh primary-kill start
   ```

3. 바로 승격한다. 출력 전체(단계별 시각, "적용한 GTID")를 보고에 붙인다

   ```bash
   infra/deploy/promote-replica.sh
   ```

4. `loadtest/run.sh collect <testid>`로 부하 결과를 받는다
5. 잃은 쓰기를 센다. 옛 원본을 띄우고(앱은 더 이상 붙지 않는다), 옛 원본에만 있는 트랜잭션을 본다

   ```bash
   loadtest/chaos.sh primary-kill stop
   ```

   ```bash
   loadtest/sql.sh db-1 --root - <<< "SELECT GTID_SUBTRACT(@@global.gtid_executed, '<적용한 GTID>') AS only_on_old_primary"
   ```

6. 승격한 DB의 구매 정합성: `loadtest/sql.sh db-2 loadtest/bin/verify-purchases.sql`

보고: 원본이 죽은 시각부터 승격이 끝난 시각까지(쓰기 복구 시간), 그동안 쓰기와 읽기 경로의 실패 건수, 5번의 결과(빈 값이면 잃은 쓰기가 없다), 6번의 출력. 이 뒤로 `run.sh ids`, `verify-purchases`, `views-total`은 옛 원본 주소를 보므로 쓰지 않는다.

### 4-4. 마지막 백업과 반납 (10:45 ~ 12:00)

1. `LOGS=true infra/deploy/backup.sh final` (10:45)
2. 백업 폴더가 PC에 있는지, `prometheus.tar.gz`의 크기가 0이 아닌지 본다
3. 11:00: `terraform plan -destroy`를 보여 주고 승인받아 반납한다. 뒷정리는 [pc-session-runbook.md](../rehearsal/pc-session-runbook.md)의 10번과 같다
4. 사용자에게 NCP 콘솔에서 서버, 스토리지, 공인 IP, NAT Gateway, 서버 이미지가 남지 않았는지 확인을 부탁한다
5. 최종 보고: 반납 시각, state 0개, 콘솔 확인 결과, 백업 폴더 목록과 크기

## 가능하면 하는 실험

앞 실험이 일찍 끝나거나 1일차 저녁(1-10), 2일차 저녁(2-2), 금요일 낮에 사용자가 시간이 날 때 한다. 순서는 B2 → H4 → S1 → G2 → H6 → M2 → H2다. 하나에 20 ~ 40분이다.

**B2 커넥션 풀**: `APP_ENV_DB_POOL_SIZE=10`, `APP_ENV_DB_REPLICA_POOL_SIZE=10`으로 `deploy.sh app` → `NOTE="B2, 풀 10" loadtest/run.sh ramp STEPS=12` → 100으로 다시. 기본값 30은 A0의 값을 쓴다. 보고: 단계별 표와 "풀 대기 최대", "MySQL 실행 중 스레드 최대".

**H4 부하 중 스키마 변경**: 배경 부하는 `loadtest/run.sh start purchase MODE=realistic RATE=100 DURATION=15m`.
1. `loadtest/sql.sh db-1 h4-ddl.sql kind=instant` → `kind=cleanup` → `kind=inplace` → `cleanup` → `kind=copy` → `cleanup`. 각 실행 시간과 그동안의 구매 p95
2. 메타데이터 락: `loadtest/sql.sh db-1 h4-mdl-holder.sql seconds=60 &` → 5초 뒤 `h4-ddl.sql kind=instant` → 10초 뒤 `loadtest/sql.sh db-1 --root h4-locks.sql` → 끝나면 `cleanup`
3. 2를 `kind=instant lwt=3`으로 다시. ALTER가 3초 만에 포기하고 구매가 살아나는지 본다

**S1 구매 전용 서버**: `loadtest/run.sh start purchase MODE=contention RATE=4 DURATION=5m`와 함께 `loadtest/run.sh mixed RATE=<한계의 60%> DURATION=4m` → `PURCHASE_SERVERS="10.10.1.13"`, `deploy.sh edge` → 다시 → 지우고 `deploy.sh edge`. 보고: 두 경우의 mixed 경로별 p95와 구매 처리량.

**G2 느린 소비**: `loadtest/chaos.sh consumers start` → `publish-now.sql count=100` → `LATENCY_MS=2000 loadtest/chaos.sh push-delay start` → `consumers stop` → 10분 동안 "Kafka 소비 지연"과 로그의 재조정(`{role="app"} |~ "Revoking|rebalanc"`)을 본다 → `APP_ENV_SPRING_KAFKA_CONSUMER_MAXPOLLRECORDS=50`으로 다시 → `push-delay stop`, 설정 삭제.

**H6 입구 캐시**: 1-5와 같은 정각 재현을 `CACHE_STRATEGY=none`, `NGINX_MICROCACHE=1s`(`deploy.sh edge`)로 한다. 끝나면 지우고 `deploy.sh edge`. HIT 비율은 아래로 본다.

```bash
ssh load-1 "for i in \$(seq 50); do curl -s -o /dev/null -D - http://10.10.0.11/updates/today | grep -i x-cache-status; done | sort | uniq -c"
```

**M2 시계 어긋남**: 정각 15분 전에 `TARGET=app-2 SKEW=3 loadtest/chaos.sh clock-skew start` → 1-5의 2, 3(`CACHE_STRATEGY=prewarm`) → `clock-skew stop`. 결과의 `publish_visible_early_ms`에 값이 있으면 공개 전에 보인 것이다. 시계를 바꾼 동안 app-2의 지표와 로그 시각도 3초 어긋난다.

**H2 복제 적용 스레드**: 2-1의 2, 3을 `loadtest/sql.sh db-2 --root h2-replica-workers.sql workers=1`과 `workers=8`로 다시 한다. 끝나면 `workers=4`.

## 매일 끝에

- `infra/deploy/backup.sh day<N>`
- `servers.env`가 기본값으로 돌아갔는지 본다: 방식 세 개, `APP_ENV_*`·`NGINX_*`·`WORKER_SERVERS`·`PURCHASE_SERVERS` 없음, `NOTIFICATION_SEND_BROKER=kafka`, 앱 서버 3대.
- 그날의 실험 보고를 모두 보냈는지 확인한다. 하지 못한 실험과 이유도 보고한다.
- 다음 날 시작 시각을 사용자에게 확인한다.
