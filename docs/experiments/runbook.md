# 본 가동 절차 (PC 세션)

사용자 PC(WSL)에서 도는 Claude 세션이 본 가동(11/26 10:00 ~ 11/29 12:00)에서 따르는 절차다. 계획 3판부터 실험은 edge-1의 실행기가 돌린다. PC 세션은 서버를 만들고, 사람이 있어야 하는 실험을 하고, 실행기에 계획을 넘기고, 결과를 가져와 보고한다. 시간표는 [experiment-plan.md](../experiment-plan.md) 4에 있다.

## 먼저 읽을 것

- [experiment-plan.md](../experiment-plan.md): 실험 40개, 누가 하는지, 시간표
- [ADR 0016](../adr/0016-실험-실행기를-edge-1에-둔다.md): 실행기를 edge-1에 둔 이유와 치르는 것
- [README.md](README.md): 실험 보고 형식과 기록 규칙
- [pc-session-runbook.md](../rehearsal/pc-session-runbook.md): 실행 환경, 비밀 값 규칙, 서버 생성과 배포 순서, 반납 순서. 예행 절차지만 본 가동도 같다
- `loadtest/README.md`("실행기로 계속 돌리기"), `infra/deploy/README.md`

## 반드시 지킬 것

0. **실험은 실행기가 돌린다.** 계획을 넘긴 뒤에는 노트북을 꺼도 된다. 사람이 하는 것은 서버 생성·배포, A0, 처음 쓰는 주입의 확인, G1, H1, D7, 백업, 반납뿐이다.
1. **비용**: plan의 `estimated_hourly_cost_krw`와 74시간 기준 예상 금액을 사용자에게 보여 주고 승인받은 뒤 apply한다. 서버 8대를 계속 켜면 시간당 1,511.2원, 74시간이면 약 111,800원이다.
2. **비밀 값**: 예행과 같다. `servers.env`, tfstate, tfplan, 토큰, 공인 IP, Tailscale IP는 출력하지도 보고하지도 않는다. 실행기의 키(`/root/.ssh/serial_runner`)도 edge-1 밖으로 꺼내지 않는다.
3. **저장소**: 커밋과 푸시를 하지 않는다. 고칠 것은 diff와 이유를 보고한다. 측정 원본(`loadtest/results/`)은 PC에 남기고, 보고에는 `.md`의 내용을 붙인다.
4. **수치를 꾸미지 않는다**: k6 결과와 Prometheus 값만 옮긴다. 같은 측정을 여러 번 했으면 전부 보고한다.
5. **실행기가 도는 동안 PC에서 서버를 바꾸지 않는다.** `deploy.sh`, `chaos.sh`, `run.sh`(조회용 명령 빼고)는 막혀 있다. `sql.sh`는 막지 않으니 SELECT만 한다. 바꿔야 하면 `runner.sh stop` 뒤에 한다.
6. **PC의 `servers.env`는 기본값으로 둔다.** 실행기는 edge-1의 사본을 고치고, stop은 PC의 값으로 되돌린다. 기본값: `CACHE_STRATEGY=prewarm`, `PURCHASE_LOCK=conditional`, `VIEW_COUNT_MODE=redis`, `NOTIFICATION_CONSUME=false`, `APP_ENV_*`·`NGINX_*`·`WORKER_SERVERS`·`PURCHASE_SERVERS` 없음, 앱 서버 3대.
7. **반납**: 11/29 12:00까지 `terraform destroy`. 11:00에는 무엇을 하고 있든 반납을 시작한다.
8. **`<한계 처리량>`**: 1-2에서 찾은 값이다. 계획을 만들 때 `--limit`으로 넣는다. 부하 비율(50%, 80% 등)과 `PEAK_RPS`가 모두 이 값에서 나온다.

## 0. 준비 (11/26 09:30까지)

1. 최신 `main`을 받는다(예행과 같은 순서). 이 문서가 있는 커밋 이후여야 한다.
   - `infra/deploy/gen-secrets.sh`를 다시 실행한다. 나중에 더한 비밀번호(`RABBITMQ_PASSWORD`)가 채워진다.
2. `infra/deploy/servers.env`를 본 가동 값으로 바꾼다.

   ```bash
   APP_SERVERS="10.10.1.11 10.10.1.12 10.10.1.13"
   LOAD_SERVER=true
   MYSQL_BUFFER_POOL=10G
   REDIS_CACHE_MAXMEMORY=2gb
   REDIS_COUNTER_MAXMEMORY=2gb
   NOTIFICATION_CONSUME=false
   ```

   핵심 3개는 알림 소비를 끈 채로 잰다(`docs/design.md` 10). 알림 실험은 실행기가 묶음 안에서 켠다.
3. `infra/terraform/terraform.tfvars`에서 `stage = "main"`, `load_test = true`. 사용자에게 `tag:serial` 인증 키를 새로 만들어 달라고 한다.

## 1일차, 목 11/26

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

- 대상 ID를 뽑는다. `다음 공개`가 `2026-11-26T13:00:00Z`여야 한다.

  ```bash
  loadtest/run.sh ids
  ```

- 중간 보고(apply 완료, 배포 완료, 확인 완료)를 보낸다.

### 1-2. A0 한계 지점 (11:30 ~ 11:50)

기본 설정, 앱 서버 3대. 초당 200건에서 시작해 200건씩 12단계(약 14분) 올린다. 실패율이나 응답 시간이 기준을 넘으면 k6가 스스로 멈춘다.

```bash
NOTE="본 가동 1일차, app 3대, db·mid s4-g3, full, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh ramp STEPS=12
```

- 결과 `.md`의 단계별 표(목표, 처리량, 실패율, p50, p95, p99)와 단계별 서버 지표 표(서버별 CPU, 커넥션 풀 대기, MySQL 실행 중 스레드)를 보고에 붙인다.
- 끝까지 멈추지 않았으면 마지막 단계에서 다시 시작해 더 올린다. 2차는 `START_RPS=2400`, 그래도 버티면 3차는 `START_RPS=<2차 마지막 단계> STEP_RPS=400`이다. 1일차는 4,600건/초까지 버텨 3차를 했다(접근 로그를 줄이고 앱과 edge를 다시 배포한 뒤).
- **한계 처리량**: 실패율 1% 미만이고 p95가 1초 미만인 마지막 단계의 처리량이다. 보고 첫 줄에 적는다.
- load-1의 CPU가 80%를 넘었으면 발생기가 먼저 한계에 닿은 것이다. 그 사실을 보고한다.

### 1-2b. A0 4차: 부하 발생기 키우기 (사용자 결정, 2026-11-26)

3차에서 load-1(s4-g3)이 7,400건/초에서 CPU 100%가 되어 서버의 한계를 재지 못했다. 사용자가 서버의 최대 부하를 먼저 재기로 정했다. load-1만 s8-g3(8 vCPU)으로 키운다.

1. `infra/terraform/terraform.tfvars`에 `load_spec = "s8-g3"`를 넣고 plan을 본다. 인증 키 등 환경 변수는 apply 때와 같은 파일에서 읽는다.
   - 변경이 **load-1의 `server_spec_code` 하나(`~ update in-place`)뿐**이어야 한다. edge-1이나 init script가 바뀌거나, 교체(`-/+`)가 있으면 apply하지 않고 보고한다.
   - `estimated_hourly_cost_krw`가 1,755.2원이다(s8-g3 481원, 2026-11-26 요금 페이지). 남은 시간(약 71시간)이면 약 17,300원이 는다.
   - 승인받고 apply. load-1을 멈추고 사양을 바꾼 뒤 다시 켠다. 서버, 디스크, IP, 호스트 키는 그대로다.
2. 확인: `ssh load-1 nproc`가 8, `ssh load-1 docker ps`에 수집기(agent)가 떠 있다, `ssh edge-1 ssh load-1 true`(실행기 접속)가 된다.
3. A0 4차. 앱은 11:50 배포 뒤 3차 부하를 받아 예열된 상태다. 기준을 넘으면 k6가 스스로 멈춘다.

   ```bash
   NOTE="A0 4차, load-1 s8-g3, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh ramp STEPS=12 START_RPS=6000 STEP_RPS=500
   ```

4. 한계 처리량은 1-2의 정의(실패율 1% 미만, p95 1초 미만인 마지막 단계)다. 그 값이 `--limit`이다. 그 단계에서 load-1 CPU가 80%를 넘었으면 함께 보고한다. 끝까지(11,500건/초) 버티면 `START_RPS=11500`으로 한 번 더 한다.
5. load-1은 본 가동 끝까지 s8-g3로 둔다. 정각 재현(A1)이 한계 처리량만큼 급증을 넣기 때문이다.

### 1-2c. 복제 지연 (1일차 A0 4차 뒤에 발견)

A0 4차 뒤 복제본이 9분 넘게 밀렸다. 복제본이 트랜잭션마다 redo와 binlog를 fsync해(innodb_flush_log_at_trx_commit=1, sync_binlog=1) 초당 약 50건만 적용했다. 실행기는 묶음마다 시작 전에 복제가 따라잡을 때까지 최대 30분 기다린다(`replica-caught-up.sql`). 그래도 A2 direct처럼 쓰기가 많은 묶음 뒤에는 그 30분을 넘길 수 있다.

복제본의 내구성을 늦출지는 사용자가 정한다. 늦추면 아래처럼 하고, 바꾸기 전과 후의 적용 속도(30초 동안 적용한 GTID 수)를 보고한다.

```bash
loadtest/sql.sh db-2 --root replica-durability.sql mode=relaxed
```

- `SET PERSIST`라 MySQL을 다시 띄워도 남는다. 원본(db-1)은 그대로 커밋마다 fsync한다.
- 대가: 복제본 서버가 갑자기 죽으면 마지막 1초쯤의 적용분이 사라져 원본에서 다시 받는다.
- 4-3(D7) 승격 전에 `mode=durable`로 되돌린다.

### 1-2d. DB 디스크 키우기 (1일차 16:10에 발견)

db-1의 부팅 디스크(SSD CB1 50GB)가 3,000 IOPS 버스트를 다 쓰고 기준 150 IOPS(GB당 3)에 묶였다(03:45:30Z부터). 그 뒤 쓰기가 있는 측정(B1, A3)이 모두 무너졌다. 디스크를 1,000GB로 키우면 기준이 3,000 IOPS가 되어 버스트 없이 유지된다. IOPS는 볼륨 크기로 정해지므로 파일 시스템을 늘리지 않아도 오른다.

1. 실행기가 멈춰 있는지 본다(`runner.sh status`).
2. `terraform.tfvars`에 `disk_gb = { db-1 = 1000, db-2 = 1000 }`(mid-1도 디스크가 묶였으면 함께)를 넣고 plan을 본다.
   - 변경이 그 서버들의 `base_block_storage_size` 하나씩(`~ update in-place`)이어야 한다. 교체(`-/+`)나 다른 변경이 있으면 apply하지 않고 보고한다.
   - `estimated_hourly_cost_krw`(db 두 대면 2,059.2원)와 남은 시간의 늘어나는 금액을 사용자에게 보여 드리고 승인받는다.
3. apply. 그 서버를 멈추고 디스크를 키운 뒤 다시 켠다. 그동안 원본이 내려가 쓰기가 실패한다.
4. 확인: `ssh db-1 lsblk /dev/vda`가 1000G, MySQL 컨테이너 healthy, 복제 실행 중이고 지연 0(`loadtest/sql.sh db-2 --root replica-caught-up.sql`), 앱 3대 UP.
   - 파일 시스템은 필요하면 늘린다(공간용, IOPS와 무관): `ssh db-1 "growpart /dev/vda <파티션 번호> && resize2fs /dev/vda<파티션 번호>"`. 번호는 `lsblk`로 본다.
5. MySQL을 다시 띄워 버퍼 풀이 비었다. 다시 채워졌는지 본다(`SHOW STATUS LIKE 'Innodb_buffer_pool_load_status'`가 completed). 그다음 3분 예열하고 그동안 db-1의 디스크 쓰기 지연과 사용률을 본다.

   ```bash
   NOTE="디스크 키운 뒤 예열" loadtest/run.sh mixed RATE=1750 DURATION=3m
   ```

6. A0 5차: 4차와 같은 조건으로 다시 잰다. 디스크가 한계가 아니어야 서버의 한계다.

   ```bash
   NOTE="A0 5차, db 디스크 1000GB, 커밋 $(git rev-parse --short HEAD)" loadtest/run.sh ramp STEPS=12 START_RPS=6000 STEP_RPS=500
   ```

7. 5차에서 입구(edge-1 nginx)의 연결 상한(연결 1,024, 디스크립터 1,024)에 걸렸다. 상한을 올리고(#57) `infra/deploy/deploy.sh edge` 뒤 6차를 같은 조건으로 잰다.
8. 6차의 한계로 `--limit`을 정하고 계획 1을 다시 만든다(1-4). 정각 재현 `none`, `ttl`은 이미 했으므로 `--a1 lock,prewarm,edge,skew`로 시작하고, 앞선 재현과 같은 급증이 되도록 `--a1-peak 7000`을 준다.

### 1-3. 처음 쓰는 주입 확인 (11:50 ~ 12:00)

실행기가 사람 없이 쓸 주입이다. 서버에서 처음 쓰므로 한 번씩 확인한다. 하나라도 안 되면 그 실험을 계획에서 빼고(1-4의 `--blocks`에서 지운다) 보고한다.

1. 지연이 100ms쯤 늘어야 한다. 늘지 않으면 `m1`의 `delay`, `loss`를 뺀다(무응답 `net-drop`은 iptables라 따로 돈다).

   ```bash
   TARGET=db-1 loadtest/chaos.sh net-delay start && ssh app-1 ping -c 3 10.10.1.21; TARGET=db-1 loadtest/chaos.sh net-delay stop
   ```

2. 시각이 3초 앞섰다가 돌아와야 한다. 안 되면 `--a1`에서 `skew`를 뺀다.

   ```bash
   TARGET=app-2 SKEW=3 loadtest/chaos.sh clock-skew start; ssh app-2 date -u +%T; date -u +%T; TARGET=app-2 SKEW=3 loadtest/chaos.sh clock-skew stop
   ```

3. 출력에 `app-1 (worker)`, `app-2 (worker)`가 나와야 한다. 확인한 뒤 바로 되돌린다. 안 되면 `m3`를 뺀다.

   ```bash
   WORKER_SERVERS="10.10.1.11 10.10.1.12" infra/deploy/deploy.sh app && infra/deploy/deploy.sh app
   ```

### 1-4. 실행기 준비와 계획 1 시작 (12:00 ~ 12:10)

1. edge-1에 배포용 키, ssh 설정, 저장소 사본을 둔다. 끝에 edge-1에서 서버 8대로 접속을 확인한다.

   ```bash
   infra/deploy/runner.sh setup
   ```

2. 계획 1을 만든다. 토 13:30에 스스로 끝난다. 화면에 시간표 요약이 나오면 사용자에게 보여 준다.

   ```bash
   python3 loadtest/plans/auto.py --start now --until "2026-11-28 13:30" --limit <한계 처리량> \
     --a1 none,ttl,lock,prewarm,edge,skew --a1-cycle none,ttl,lock,prewarm,edge --a1-every 2 --real none,prewarm \
     --blocks "b1,a3,a2,d1,d2,d4,f1,c1,e2@2026-11-26T22:08,d3@2026-11-27T22:07,d5,d6,m1,g5,m3,e1,b2,h4,s1,g2,h2,b3,c2,c3,m4" \
     --fill a2,a3 > loadtest/results/plan-1.txt
   ```

3. 넘긴다. 시작하면 노트북을 닫아도 된다.

   ```bash
   infra/deploy/runner.sh start loadtest/results/plan-1.txt
   ```

4. 보고: 시작 시각, 시간표 요약(묶음 이름과 시각), 넣지 못한 묶음이 있으면 그 목록.

### 1-5. 실행기가 도는 동안

사용자가 있을 때마다(하루에 한 번 이상) 아래를 한다.

1. 상태를 본다. 시작한 묶음 수, 지금 묶음, 건너뛴 묶음, 실패한 줄, 끝내지 않은 주입, 서버별 디스크 사용률이 나온다. 큐는 묶음을 시작할 때 edge-1, db-1, db-2, mid-1 중 하나라도 디스크가 90%를 넘으면 스스로 멈춘다.

   ```bash
   infra/deploy/runner.sh status
   ```

2. 결과를 가져온다. `loadtest/results/runner/`에 쌓인다. 여러 번 해도 된다.

   ```bash
   infra/deploy/runner.sh collect
   ```

3. 결과 `.md`의 서버 지표가 시나리오 전체 평균이면(#54 전에 시작한 계획의 정시 공개 측정) 구간별로 다시 뽑는다. 정시 공개(`publish-spike`)는 공개 전 1분, 공개 후 1분, 공개 후 1 ~ 3분으로 나뉜다.

   ```bash
   loadtest/run.sh stats <testid>
   ```

4. 지난 보고 뒤에 끝난 묶음을 보고한다. 묶음마다 [README.md](README.md)의 형식으로, 결과 `.md`의 표와 아래 "실험별로 볼 것"의 항목을 붙인다. 큐 기록(`*-queue.log`)에서 그 묶음의 `실패`, `건너뛴다`, `늦었다` 줄도 함께 보낸다.
5. 이상하면 멈춘다. 같은 묶음이 계속 실패하거나, 배포가 실패해 큐가 멈췄거나("큐를 멈춘다"), 결과가 앞의 같은 측정과 크게 다르면 아래를 하고 보고한다. 멈추면 끝내지 않은 주입, 실험 SQL, 설정이 기본값으로 돌아간다.

   ```bash
   infra/deploy/runner.sh stop
   ```

   원인을 고친 뒤, 남은 묶음으로 계획을 다시 만들어(`--start now`, 끝난 묶음은 `--blocks`에서 지운다) 다시 `start` 한다.

## 2일차, 금 11/27

사람이 할 일은 없다. 사용자가 있는 저녁에 1-5를 한다. E2(목 밤 8시간)의 결과도 이때 보고한다. 계획 1은 22:00 실제 공개 ②와 D3를 스스로 한다.

## 3일차, 토 11/28

### 3-1. G1 Kafka 3대 (13:30 ~ 15:30)

0. 준비. PC 저장소를 pull한다(#61 G1·H1을 load-1 안에서 돌린다, #62 백업 확인). Windows 저장소를 먼저, 그다음 WSL 저장소를 pull한다. 그리고 PC 회선 속도를 잰다. 이 값으로 7번과 4일차의 백업 방식을 고른다(4일차의 "백업 방식").

   ```bash
   time (ssh edge-1 "head -c 52428800 /dev/urandom" < /dev/null > /dev/null)
   ```

   보고: 걸린 시간과 초당 MB, Tailscale이 직접 연결인지 중계(DERP)인지. IP와 기기 이름은 빼고 보고한다. 11/27 교육기관 네트워크에서는 중계, 초당 0.82MB였다.

   백업과 G1이 처음 쓰는 이미지를 미리 받아 둔다. 서버가 NAT로 받으므로 PC 회선과 상관없다.

   ```bash
   ssh edge-1 docker pull -q busybox:1.36
   ```

   ```bash
   ssh load-1 docker pull -q apache/kafka:4.0.0
   ```
1. 계획 1이 끝났는지 본다(13:30에 끝난다). 아직 돌면 `runner.sh stop`. 그다음 `collect`와 1-5의 보고를 한다.
2. `terraform.tfvars`에 `kafka_cluster = true`를 넣고 plan을 보여 준다. 브로커는 High CPU(`c2-g3`)다(#68, Standard G3는 생성 한도로 막혔다). 서버 3대가 늘고 시간당 약 2,349.6원(지금 2,059.2원 + 3대 276원 + 디스크 14.4원)이 된다. `c2-g3`는 시간 92원이다(요금 페이지 High CPU-g3 표, 11/28 확인). 승인받고 apply
3. `terraform output -raw ssh_config`로 `~/.ssh/config`를 다시 맞춘다(`use-tailscale-ip.sh`도 다시). kafka-1 ~ 3의 `bootstrap done`을 확인한다. `~/.ssh/config`의 `StrictHostKeyChecking accept-new` 블록의 `Host` 줄에 `kafka-*`가 있는지 본다. 없으면 넣는다. `terraform output`은 이 옵션을 넣지 않아서, 빠지면 처음 접속할 때 호스트 키를 묻다가 막힌다(`deploy.sh kafka-cluster`, `kafka-g1.sh`는 터미널 없이 접속한다)
4. `servers.env`의 `KAFKA_CLUSTER=true` → `infra/deploy/deploy.sh kafka-cluster` → `deploy.sh edge` → `deploy.sh agent`
5. 측정. 각각 두 번씩 한다

   ```bash
   loadtest/kafka-g1.sh all 600000 20000 15
   ```

   ```bash
   loadtest/kafka-g1.sh 1 600000 20000 15
   ```

6. `KAFKA_CLUSTER=false`, `terraform.tfvars`의 `kafka_cluster = false` → plan(3대 삭제) 승인 → apply → `deploy.sh edge`, `deploy.sh agent`, ssh 설정 정리

보고: acks별 확인받은 수, 유실, 중복, 확인이 끊긴 가장 긴 시간, 새 리더 확인까지의 시간(네 번 모두). 앱이 쓰는 mid-1의 Kafka는 건드리지 않는다.

7. 시험 백업. 실행기가 쉬는 이때 한 번 받아 둔다. 일요일에 무슨 일이 생겨도 토요일까지의 자료가 남고, 백업에 걸리는 시간을 잰다. 6번의 `deploy.sh edge`가 Prometheus를 다시 띄울 수 있으므로 6번이 끝난 뒤에 한다. 부하 측정과 겹치지 않게 계획 2 전에 한다. 회선이 느려 계획 2가 15:40보다 늦어져도 된다(`--start now`). 0.82MB/s면 약 46분이다.

   ```bash
   time LOGS=true infra/deploy/backup.sh day3
   ```

   백업이 도는 동안 PC가 잠들지 않게 한다. 1로 끝나면 잘린 파일이 있다는 뜻이다. 알려 준 `STEPS=...` 명령으로 그 단계만 다시 받아 바꾼다.

   보고: 걸린 시간, `prometheus.tar.gz`와 `loki.tar.gz`의 크기.

### 3-2. 계획 2 시작 (15:40)

일 07:30에 스스로 끝난다. B4(과부하)는 이 계획에서 한다. 부하는 B1의 앱 1대 결과(그 한계 처리량)의 2배를 `--b4-rate`로 준다. 3대의 한계를 2배로 넘기면 부하 발생기(load-1)가 먼저 한계에 닿기 때문이다. 계획 1에서 다시 재야 할 묶음(실패했거나 건너뛰었거나 값이 이상했던 것)이 있으면 `--blocks`에 함께 넣는다.

한계는 A0 6차의 10,000, B4 부하는 B1 앱 1대(3,414건/초)의 2배인 6,800이다. 정각 재현은 계획 1b와 같은 급증이 되도록 `--a1-peak 7000`을 준다. 빠뜨리면 급증이 한계(10,000)를 따라가 앞선 재현과 비교할 수 없다.

```bash
python3 loadtest/plans/auto.py --start now --until "2026-11-29 07:30" --limit 10000 --a1-peak 7000 \
  --a1-cycle none,ttl,lock,prewarm,edge --real notify --blocks "b4,<다시 잴 묶음>" --b4-rate 6800 \
  --fill a2,a3 > loadtest/results/plan-2.txt
```

```bash
infra/deploy/runner.sh start loadtest/results/plan-2.txt
```

22:00 실제 공개 ③은 알림을 켜고 잰다. 공개분의 알림이 다 적재될 때까지 실행기가 기다린다.

## 4일차, 일 11/29

**11:00에는 무엇을 하고 있든 반납을 시작한다.** 회선이 느려 마지막 백업을 받는 중이면 끝나는 대로 시작하되 11:15를 넘기지 않는다. D7은 10:00까지 시작하지 못하면 하지 않는다.

**백업 방식.** 시작할 때 3-1의 0번처럼 회선 속도를 잰다. 백업은 회선만 쓰고 edge-1의 CPU는 거의 쓰지 않는다(느린 회선에서는 압축이 거의 논다). 그래서 회선이 느리면 시간 칸을 따로 비우지 않고 edge-1을 쓰지 않는 일과 나란히 돌린다.

- 11/28 시험 백업(`LOGS=true`, 직접 연결 초당 약 10MB)은 25분 51초 걸렸다. Prometheus는 1분 9초, Loki 1.2GB는 24분 17초(초당 0.81MB)였다. 회선이 아니라 edge-1 쪽(압축이나 작은 파일 읽기)이 병목이다. 일요일에는 Loki가 약 1.8GB라 40분 안팎이다. **그래서 회선이 빨라도 아래 순서로 한다.**
- 순서:
  1. 4-1의 `before-d7`을 다른 창에서 시작하고 바로 4-2(H1)를 한다. H1은 edge-1을 쓰지 않는다.
  2. 4-3(D7)은 `before-d7`과 H1이 모두 끝난 뒤 시작한다.
  3. 4-4의 `final`은 `LOGS` 없이 받는다. 4-3의 4번(D7 부하 결과)을 받은 직후, 늦어도 10:30에 다른 창에서 시작하고 그동안 4-3의 5 ~ 6번을 한다.
  4. 그러면 08:00 뒤의 로그는 백업에서 빠진다. D7 보고에 로그가 필요하면 teardown 전에 그 시간대만 Loki에서 뽑는다.
- 백업이 도는 동안 PC가 잠들지 않게 한다.

### 4-1. 결과와 백업 (08:00 ~ 08:30)

계획 2는 07:30에 끝났다. 아직 돌면 `runner.sh stop`. D7은 되돌릴 수 없으므로 그 전에 모두 받는다.

```bash
infra/deploy/runner.sh collect
```

```bash
LOGS=true infra/deploy/backup.sh before-d7
```

계획 2의 결과를 1-5처럼 보고한다.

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

0. 복제본의 내구성을 늦춰 두었으면(1-2c) 먼저 되돌린다. 승격하면 원본이 되기 때문이다: `loadtest/sql.sh db-2 --root replica-durability.sql mode=durable`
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

### 4-4. 실행기 지우기, 마지막 백업, 반납 (10:45 ~ 12:00)

1. 실행기의 키와 `servers.env` 사본을 지운다. 결과를 한 번 더 가져온 뒤 지운다.

   ```bash
   infra/deploy/runner.sh teardown
   ```

2. `LOGS=true infra/deploy/backup.sh final` (10:45). 회선이 느리면 위의 "백업 방식"대로 `LOGS` 없이 더 일찍 시작한다
3. `backup.sh`가 0으로 끝났는지 본다. 두 큰 파일은 `gzip -t`로 확인한다. 1로 끝났으면 잘린 파일이 있다는 뜻이다. 알려 준 `STEPS=...` 명령으로 그 단계만 다시 받아 바꾼다. 백업 폴더가 PC에 있는지도 본다
4. 11:00: `terraform plan -destroy`를 보여 주고 승인받아 반납한다. 뒷정리는 [pc-session-runbook.md](../rehearsal/pc-session-runbook.md)의 10번과 같다
5. 사용자에게 NCP 콘솔에서 서버, 스토리지, 공인 IP, NAT Gateway, 서버 이미지가 남지 않았는지 확인을 부탁한다
6. 최종 보고: 반납 시각, state 0개, 콘솔 확인 결과, 백업 폴더 목록과 크기

## 실험별로 볼 것

실행기의 결과 `.md`에는 k6 표와 측정 구간의 서버 지표가 있다. 아래는 그 밖에 보고에 붙일 것이다. 묶음 이름은 계획과 큐 기록에 나오는 이름이다. Grafana 구간은 결과 `.md`의 링크로 연다.

| 묶음 | 결과 파일 | 더 볼 것 (Grafana 패널, SQL 출력) |
|---|---|---|
| `a1:<방식>`, `a1-real:<방식>` | `publish-spike` | `새 회차가 목록에 보이기까지`, "MySQL 초당 질의", "카탈로그 캐시 (결과별)", "DB 커넥션 풀"을 공개 전후로. `a1:edge`는 입구 1초 캐시(H6), `a1:skew`는 `publish_visible_early_ms`(M2) |
| `a2:<방식>` | `views-likes` 두 개, `views-total` 세 번 | 늘어난 조회수와 `/episodes/{id} 200` 통과 수(반영률), "조회수 기록과 유실", "조회수 일괄 반영 (5분 합계)", "InnoDB 행 락 대기와 교착 상태" |
| `a3:<방식>` | `purchase` 세 모드, `verify-purchases` 세 번 | "구매 (차감 방식·결과별)", "구매 재시도 (원인별)", "InnoDB 행 락 대기와 교착 상태". `none`은 어긋난 건수가 결과다 |
| `b1:<대수>`, `b2:<크기>`, `b3:<off\|on>` | `ramp` | 단계별 표, 단계별 서버 지표, 한계 처리량(A0과 비교) |
| `b4:<off\|on>` | `mixed`(앱 1대, 그 한계의 2배) | 실패율, 429 수, 통과한 요청의 p95, app-1 CPU. 제한은 앱 1대 한계에 건다 |
| `c1`, `h2:<스레드>` | `write-read`, `repl-lag.csv` | 흐름별 `write_read_stale`, `write_read_visible_ms`, 복제 지연 분포(p50, p95, p99, 최대), "복제 지연" |
| `c2` | `views-likes`, `views-total` 두 번 | 늘어난 조회수와 성공한 조회 수의 차이(빠졌는지, 두 번 더했는지) |
| `c3:<aof\|noaof>` | `views-likes`, `views-total` 두 번 | 잃은 조회수. AOF 켬과 끔의 차이 |
| `d1`, `d2` | `mixed` | 응답 시간, 오류율, "MySQL 초당 질의", 되돌린 뒤 정상까지 걸린 시간. `d2`는 잃은 조회수 |
| `d3:<날짜>` | `d3-notifications` 두 번 | 소비자 3과 6의 발송 시간(`last_at - first_at`), 적재 수와 기대 수, `notification_duplicate_skipped_total` |
| `d4` | `mixed` | 댓글 작성의 p95와 실패율, "판별 서킷 브레이커 상태", "댓글 판별 호출 결과", 되돌린 뒤 PENDING이 풀리는 시간 |
| `d5:<before\|after>` | `mixed` | 실패 건수와 이어진 시간, 읽기·쓰기 경로의 p95, "DB 커넥션 풀" 대기 수, 원본의 질의 수와 CPU, `datasource_replica_fallback_total`, 복제본으로 돌아오는 시간 |
| `d6` | `mixed` | 실패 건수(GET과 POST), nginx 로그의 502(`{service="nginx"} \|= " 502 "`), 다시 넣은 뒤 서버별 "초당 요청 수" |
| `e1:<방식>` | `mixed` | 큐 기록의 배포 시작과 끝 사이 실패 건수(GET과 POST), nginx 502·504, 배포에 걸린 시간 |
| `e2` | `mixed`(8시간) | 시작과 끝의 "JVM 힙 사용량", "DB 커넥션 풀", "디스크 사용률 (/)", "Kafka 소비 지연". 계속 오르기만 한 값 |
| `f1` | `f1-explain` 두 번, `mixed` | 질의별 `actual time`과 읽은 행 수의 전후, 경로별 p95(A0의 같은 부하와 비교) |
| `g2:<조건>` | (k6 없음) | 10분 동안 "Kafka 소비 지연", 로그의 재조정(`{role="app"} \|~ "Revoking\|rebalanc"`) |
| `g5:<a ~ g>` | `d3-notifications` | 조건마다 기대 수, 적재 수, 발송 시간, 초당 적재 수, "Kafka 소비 지연"·"RabbitMQ 큐 (실험 G5)"·"알림 적재와 푸시", mid-1과 app-1의 CPU |
| `h4` | `h4-ddl`, `h4-locks` | 변경 방식마다 걸린 시간과 그동안의 구매 p95, 메타데이터 락 대기 목록, `lwt=3`에서 ALTER가 포기했는지 |
| `m1:<조건>` | `mixed` | 실패 건수, p95와 p99, "DB 커넥션 풀"의 사용 중·대기 수, 되돌린 뒤에도 묶인 요청. D5(연결 거부)와 나란히 |
| `m3` | `d3-notifications` 두 번, `views-total` 두 번 | 적재 수와 기대 수, 늘어난 조회수와 성공한 조회 수, app-1을 죽인 뒤 app-2가 이어받은 시간, 로그의 중복 실행 흔적(`{role="app"} \|= "published"`를 서버별로) |
| `m4:<rr\|least>` | `mixed` | 전체와 서버별 p99, 서버별 "초당 요청 수" |
| `s1:<mono\|split>` | `mixed`, `purchase` | 두 경우의 mixed 경로별 p95와 구매 처리량 |

## 실행기 없이 손으로 할 때

실행기가 고장 나면 계획 파일(`loadtest/results/plan-N.txt`)의 묶음을 그대로 손으로 친다. 명령은 이렇게 바뀐다. `reset`은 PC의 `servers.env`를 기본값으로 되돌리는 것이다.

| 계획의 줄 | 손으로 |
|---|---|
| `set 이름=값`, `unset 이름` | `servers.env`를 고친다 |
| `deploy [이름=값] <역할>` | `[이름=값] infra/deploy/deploy.sh <역할>` |
| `note <글>` + `run <인자>` | `NOTE="<글>" loadtest/run.sh <인자>` |
| `run start ...` 뒤의 `collect` | 출력된 testid로 `loadtest/run.sh collect <testid>` |
| `chaos [이름=값] <주입> start\|stop` | `[이름=값] loadtest/chaos.sh <주입> start\|stop` |
| `sql ...`, `lag <초>` | `loadtest/sql.sh ...`, `loadtest/repl-lag.sh <초>` |
| `poll <한도> <간격> sql ...` | 같은 `sql.sh`를 성공할 때까지 되풀이한다 |
| `bg <명령>` ... `wait` | 다른 창에서 함께 돌린다 |
