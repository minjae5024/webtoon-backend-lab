# 서버 배포

서버에 역할별 Compose를 올리고 띄우는 스크립트다. 전부 사용자 PC에서 실행한다. 결정 근거는 [ADR 0012](../../docs/adr/0012-배포는-역할별-compose와-ssh-스크립트로-한다.md)에 있다.

| 파일 | 하는 일 |
|---|---|
| `gen-secrets.sh` | `servers.env`를 만들고 비어 있는 비밀번호를 무작위 값으로 채운다 |
| `deploy.sh <역할>` | 역할의 Compose와 `.env`를 서버에 올리고 `docker compose up -d` |
| `setup-replication.sh` | db-2를 db-1의 복제본으로 붙인다 |
| `load-data.sh [규모] [기준 날짜]` | db-1에서 더미 데이터를 만들어 적재하고, 캐시를 비우고, 검색 색인을 다시 만든다 |
| `rehearsal/run.sh` | 위 스크립트를 로컬 Docker에서 그대로 돌려 본다 |
| `rehearsal/check-monitoring.py` | 지표·로그 수집과 Grafana 대시보드 질의를 확인한다(로컬 예행과 서버 공용) |
| `check-monitoring.sh` | 위 확인을 edge-1에 올려 서버에서 돌린다 |
| `use-tailscale-ip.sh` | WSL에서 edge-1의 `HostName`을 Tailscale IP로 바꾼다(MagicDNS가 풀리지 않을 때) |
| `backup.sh [이름]` | 지표 스냅샷, Grafana 주석, 부하 결과, 서버 상태를 `backup/`으로 내려받는다(`LOGS=true`면 로그까지) |
| `promote-replica.sh` | 원본(db-1)을 잃었을 때 db-2를 원본으로 올리고 앱이 db-2에 쓰게 다시 배포한다(실험 D7). 되돌리기는 없다 |
| `replay.sh <백업 폴더>` | 서버를 반납한 뒤 백업으로 Prometheus와 Grafana를 PC에서 다시 띄운다 |

| 역할 | 서버 | 띄우는 것 |
|---|---|---|
| `mid` | mid-1 (10.10.1.31) | Redis 캐시(6379), Redis 집계(6380), Kafka(9092), PostgreSQL(5432), RabbitMQ(5672, 실험 G5) |
| `db-primary` | db-1 (10.10.1.21) | MySQL 원본 |
| `db-replica` | db-2 (10.10.1.22) | MySQL 복제본 |
| `app` | app-1~3 (10.10.1.11~13) | 앱. app-1만 worker와 가짜 판별 서버를 맡는다 |
| `edge` | edge-1 (10.10.0.11, 공인 IP) | nginx, Prometheus(9090), Loki(3100), Grafana(127.0.0.1:3000) |
| `agent` | 모든 서버 | node-exporter(9100), Alloy(컨테이너 로그 → Loki) |
| `kafka-cluster` | kafka-1 ~ 3 (10.10.1.51 ~ 53) | 실험 G1용 Kafka 브로커 3대(복제 3, min.insync 2). kafka-1에 kafka-exporter(9308). `servers.env`의 `KAFKA_CLUSTER=true`일 때 |

저장소 서버에는 지표 수집기가 함께 뜬다: mysqld-exporter(9104), redis_exporter(9121 캐시, 9122 집계), kafka-exporter(9308), postgres-exporter(9187). RabbitMQ는 자체 지표(15692)를 낸다.

## 1. 준비

1. 서버를 만든다. 비용이 드므로 예상 비용을 확인한 뒤 실행한다. (`infra/terraform/README.md`)
2. `terraform output -raw ssh_config`를 `~/.ssh/config`에 붙인다. `ssh db-1`처럼 이름으로 들어갈 수 있게 된다.
3. 서버 초기화가 끝났는지 본다. 서버마다 마지막 줄이 `bootstrap done`이어야 한다.

   ```bash
   for h in edge-1 app-1 db-1 db-2 mid-1; do ssh $h tail -1 /var/log/serial-bootstrap.log; done
   ```

4. 설정 파일을 만든다.

   ```bash
   infra/deploy/gen-secrets.sh
   ```

   `infra/deploy/servers.env`에서 아래를 직접 채운다. 이 파일은 git에서 빠져 있다.
   - `GHCR_USER`, `GHCR_TOKEN`: 앱 이미지를 받을 GitHub 계정과 `read:packages` 권한 토큰
   - `ADMIN_CIDRS`: 관리자 PC의 공인 IP. `terraform.tfvars`의 `admin_cidrs`와 같게
   - 메모리: 예행(s2-g3, 8GB)은 기본값, 본 가동의 db·mid(s4-g3, 16GB)는 `MYSQL_BUFFER_POOL=10G`, `REDIS_*_MAXMEMORY=2gb` 정도

## 2. 처음 띄우기

순서를 지킨다. 앱은 Kafka, Redis, DB가 있어야 뜨고, 복제는 데이터를 넣기 전에 붙여야 원본의 처음부터 따라간다.

```bash
infra/deploy/deploy.sh mid
```

```bash
infra/deploy/deploy.sh db-primary
```

```bash
infra/deploy/deploy.sh db-replica
```

```bash
infra/deploy/setup-replication.sh
```

```bash
infra/deploy/deploy.sh app
```

앱이 뜨면 Flyway가 원본에 스키마를 만들고, 복제본에도 따라간다. 그다음 데이터를 넣는다.

```bash
infra/deploy/load-data.sh full
```

입구와 모니터링을 띄우고, 모든 서버에 지표·로그 수집기를 띄운다.

```bash
infra/deploy/deploy.sh edge
```

```bash
infra/deploy/deploy.sh agent
```

## 3. 확인

```bash
curl -s http://<edge 공인 IP>/series?size=3
```

```bash
ssh app-1 curl -s http://10.10.1.11:8080/actuator/health
```

```bash
ssh db-2 "cd /opt/serial/db-replica && docker compose exec -T mysql sh -c 'MYSQL_PWD=\$MYSQL_ROOT_PASSWORD mysql -uroot -e \"SHOW REPLICA STATUS\G\"'" | grep -E "Running:|Behind"
```

지표·로그 수집과 대시보드 질의를 한 번에 확인한다.

```bash
infra/deploy/check-monitoring.sh
```

Grafana는 edge-1의 127.0.0.1에만 열려 있다. SSH 터널로 들어간다. 계정은 `admin`, 비밀번호는 `servers.env`의 `GRAFANA_ADMIN_PASSWORD`다.

```bash
ssh -N -L 3000:127.0.0.1:3000 edge-1
```

브라우저에서 `http://localhost:3000`을 연다. 첫 화면이 "연재 플랫폼 개요" 대시보드다. Prometheus의 수집 대상은 아래로 본다.

```bash
ssh edge-1 "curl -s http://10.10.0.11:9090/api/v1/targets?state=active" | python3 -c "import json,sys; [print(t['health'], t['labels']['job'], t['labels'].get('host')) for t in json.load(sys.stdin)['data']['activeTargets']]"
```

로그는 Grafana의 Explore에서 Loki를 고르고 `{role="app"} |= "ERROR"`처럼 찾는다. nginx 접근 로그의 `rid=`와 앱 로그 줄의 `[...]`가 같은 요청 식별자다. nginx 접근 로그는 오류(4xx, 5xx)와 0.5초 이상 걸린 요청만 남긴다. 정상 응답까지 남기면 본 가동의 요청 수(사흘에 1억 건 넘게)로 edge-1 디스크가 찬다. nginx와 앱의 컨테이너 로그는 100MB × 3개로 자른다.

외부에서는 공개 경로(GET `/series`, `/series/{id}`, `/series/{id}/episodes`, `/updates/today`, `/rankings/realtime`, `/search/mood`, `/episodes/{id}/comments`)만 열리고, 나머지는 403이어야 한다. VPC 안과 `ADMIN_CIDRS`에서는 전부 열린다.

## 4. 바꾸기

- 앱 새 버전: main에 병합하면 CI가 이미지를 올린다. `deploy.sh app`을 다시 실행한다.
- 측정 방식 전환: `servers.env`의 `CACHE_STRATEGY`, `PURCHASE_LOCK`, `VIEW_COUNT_MODE`를 고치고 `deploy.sh app`. 부하 테스트와 장애 주입은 `loadtest/README.md`에 있다.
- 실험용 설정: `servers.env`에 `APP_ENV_이름=값`을 넣고 `deploy.sh app`. 앱 컨테이너에 `이름=값`으로 들어간다(커넥션 풀 크기, 스레드 수, 가상 스레드, Kafka 소비 설정 등. 예시는 `servers.env.example` 끝). 실험이 끝나면 지우고 다시 배포한다.

  ```bash
  APP_ENV_DB_POOL_SIZE=100
  APP_ENV_SPRING_THREADS_VIRTUAL_ENABLED=true
  ```
- 알림 발송 브로커(실험 G5): `servers.env`의 `NOTIFICATION_SEND_BROKER=rabbitmq`로 바꾸고 `deploy.sh app`. 분배한 발송 메시지가 Kafka 대신 RabbitMQ 큐(`notification.send`)로 간다. 공개 이벤트는 그대로 Kafka로 간다. 예전에 만든 `servers.env`는 `gen-secrets.sh`를 다시 실행해 `RABBITMQ_PASSWORD`를 채운다.
- 입구 실험 설정: `servers.env`의 `NGINX_LB`(분배 방식), `NGINX_MICROCACHE`(공개 GET 1초 캐시), `NGINX_RATE_LIMIT`(입구 전체 초당 한도), `PURCHASE_SERVERS`(구매 전용 서버)를 넣고 `deploy.sh edge`. 지우고 다시 배포하면 돌아온다.
- 알림 소비: `NOTIFICATION_CONSUME=false`로 배포하면 app-1의 알림 소비자가 멈춘 채로 뜬다. 떠 있는 동안에는 `loadtest/chaos.sh consumers start|stop`으로 바꾼다.
- 앱 서버 증설: Terraform `load_test = true`로 app-2, app-3, load-1을 만든 뒤 `APP_SERVERS="10.10.1.11 10.10.1.12 10.10.1.13"`, `LOAD_SERVER=true`로 고치고 `deploy.sh app`, `deploy.sh edge`, `deploy.sh agent`. edge를 다시 배포하면 nginx 업스트림과 Prometheus 수집 대상이 함께 바뀐다.
- 실험 실행기: `runner.sh setup`으로 edge-1에 배포용 키와 저장소 사본을 두면, 계획을 edge-1이 돌린다(`runner.sh start|status|collect|stop|teardown`, `loadtest/README.md`). 도는 동안 PC의 `deploy.sh`는 멈춘다. 반납 전에 `runner.sh teardown`으로 키와 `servers.env` 사본을 지운다. ([ADR 0016](../../docs/adr/0016-실험-실행기를-edge-1에-둔다.md))
- 특정 커밋으로 되돌리기: `APP_IMAGE`의 태그를 `latest` 대신 커밋 해시로 바꾸고 `deploy.sh app`.
- Docker Hub가 `429 Too Many Requests`를 돌려줄 때: 사설 서버는 NAT Gateway의 IP 하나로 Docker Hub에 가므로 익명 요청 한도를 함께 쓴다. `deploy.sh`는 버전을 고정한 이미지를 서버에 없을 때만 받지만, 처음 띄울 때 걸리면 서버에서 `docker login`(무료 계정)을 한 뒤 다시 실행한다. Prometheus 계열 이미지는 quay.io에서 받는다.
- GHCR 토큰이 없을 때: PC에서 이미지를 직접 옮긴다.

  ```bash
  docker save ghcr.io/minjae5024/webtoon-backend-lab/app:latest | ssh app-1 docker load
  ```

## 5. 백업과 반납 뒤 보기

본 가동 동안 매일 끝에, 그리고 반납 직전에 백업한다. 서버를 반납하면 지표와 로그가 함께 사라지기 때문이다.

```bash
infra/deploy/backup.sh day1
```

```bash
LOGS=true infra/deploy/backup.sh final
```

- Prometheus 스냅샷은 관리 API(`--web.enable-admin-api`)로 뜬다. 이 포트(9090)는 ACG가 VPC 안에서만 받는다.
- `backup/`은 git에서 빠져 있다. 크다(지표만 수백 MB 예상).

반납한 뒤 그래프를 다시 그릴 때는 백업 폴더로 Prometheus와 Grafana를 PC에서 띄운다. 서버와 같은 대시보드가 뜨고, 장애 주입 주석도 다시 찍힌다. 수집은 하지 않는다.

```bash
infra/deploy/replay.sh backup/20261129-1100-final
```

```bash
infra/deploy/replay.sh down
```

## 6. 로컬 예행

서버를 만들기 전에 이 디렉터리의 스크립트를 로컬 Docker(Linux)에서 그대로 돌려 본다. 비용이 들지 않는다.

```bash
infra/deploy/rehearsal/run.sh up
```

```bash
infra/deploy/rehearsal/run.sh smoke
```

```bash
infra/deploy/rehearsal/run.sh down
```

- 서버의 고정 IP를 가진 Docker 네트워크(10.10.0.0/16)를 만들고, 역할마다 `rehearsal/override/<역할>.yml`을 덧붙인다. mid-1의 네 컨테이너는 IP 하나를 함께 쓴다.
- `ssh`는 `rehearsal/fakebin/ssh`가 가로채 이 장비에서 실행한다. 서버의 `/opt/serial`은 `rehearsal/.work/opt`로 바뀐다.
- `smoke`는 `load-data.sh small`로 적재한 뒤 아래를 확인한다.
  - 복제와 복제본 쓰기 차단
  - 외부 사용자(172.31.250.50), 관리자 PC(172.31.250.99), VPC 안(10.10.1.41) 세 위치에서 경로 제한
  - Prometheus 수집 대상이 전부 up인지, Loki에 앱 로그가 들어오는지, Grafana 데이터 소스와 대시보드, 대시보드 질의가 오류 없이 실행되는지
- 한 장비라 서버 지표·로그 수집기(agent)는 edge-1에만 띄운다. 이 장비의 모든 컨테이너 로그가 edge-1 이름으로 모인다.
- 서버 사이의 네트워크 지연, ACG, NAT Gateway는 확인하지 못한다. 그것은 서버 예행에서 본다.
- 실행기(`runner.sh`)도 예행에서 돈다. 가짜 ssh를 알아보고 키와 ssh 설정은 건너뛰며, `systemd-run` 대신 `nohup`으로 띄운다. `SERVERS_ENV`와 `PATH`를 예행 값으로 주고 실행한다.

  ```bash
  SERVERS_ENV=infra/deploy/rehearsal/.work/servers.env PATH=$PWD/infra/deploy/rehearsal/fakebin:$PATH infra/deploy/runner.sh setup
  ```

- 예행 데이터는 작품이 50개라 정각 재현 계획은 `auto.py --a1-count 40`으로 만든다.
