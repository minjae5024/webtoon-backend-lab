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

## 2일차 이후

2차 도구(장애 주입 추가, SQL 모음, nginx 토글, 밤 자동 실행)가 병합되면 클라우드 세션이 이 문서에 2일차 절차를 더하고 메시지로 알린다. 그 전에는 [experiment-plan.md](../experiment-plan.md)의 시간표에서 지금 코드로 할 수 있는 실험(A2, D1, D2, D4)만 한다.

## 매일 끝에

- `infra/deploy/backup.sh day<N>`
- 그날의 실험 보고를 모두 보냈는지 확인한다.
- 다음 날 시작 시각과 PC를 켜 둘지 사용자에게 확인한다.
