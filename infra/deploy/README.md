# 서버 배포

서버에 역할별 Compose를 올리고 띄우는 스크립트다. 전부 사용자 PC에서 실행한다. 결정 근거는 [ADR 0012](../../docs/adr/0012-배포는-역할별-compose와-ssh-스크립트로-한다.md)에 있다.

| 파일 | 하는 일 |
|---|---|
| `gen-secrets.sh` | `servers.env`를 만들고 비어 있는 비밀번호를 무작위 값으로 채운다 |
| `deploy.sh <역할>` | 역할의 Compose와 `.env`를 서버에 올리고 `docker compose up -d` |
| `setup-replication.sh` | db-2를 db-1의 복제본으로 붙인다 |
| `load-data.sh [규모] [기준 날짜]` | db-1에서 더미 데이터를 만들어 적재하고, 캐시를 비우고, 검색 색인을 다시 만든다 |
| `rehearsal/run.sh` | 위 스크립트를 로컬 Docker에서 그대로 돌려 본다 |

| 역할 | 서버 | 띄우는 것 |
|---|---|---|
| `mid` | mid-1 (10.10.1.31) | Redis 캐시(6379), Redis 집계(6380), Kafka(9092), PostgreSQL(5432) |
| `db-primary` | db-1 (10.10.1.21) | MySQL 원본 |
| `db-replica` | db-2 (10.10.1.22) | MySQL 복제본 |
| `app` | app-1~3 (10.10.1.11~13) | 앱. app-1만 worker와 가짜 판별 서버를 맡는다 |
| `edge` | edge-1 (10.10.0.11, 공인 IP) | nginx |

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

마지막으로 입구를 연다.

```bash
infra/deploy/deploy.sh edge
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

외부에서는 공개 경로(GET `/series`, `/series/{id}`, `/series/{id}/episodes`, `/updates/today`, `/rankings/realtime`, `/search/mood`, `/episodes/{id}/comments`)만 열리고, 나머지는 403이어야 한다. VPC 안과 `ADMIN_CIDRS`에서는 전부 열린다.

## 4. 바꾸기

- 앱 새 버전: main에 병합하면 CI가 이미지를 올린다. `deploy.sh app`을 다시 실행한다.
- 측정 방식 전환: `servers.env`의 `CACHE_STRATEGY`, `PURCHASE_LOCK`, `VIEW_COUNT_MODE`를 고치고 `deploy.sh app`.
- 앱 서버 증설: Terraform `load_test = true`로 app-2, app-3을 만든 뒤 `APP_SERVERS="10.10.1.11 10.10.1.12 10.10.1.13"`으로 고치고 `deploy.sh app`, `deploy.sh edge`.
- 특정 커밋으로 되돌리기: `APP_IMAGE`의 태그를 `latest` 대신 커밋 해시로 바꾸고 `deploy.sh app`.
- GHCR 토큰이 없을 때: PC에서 이미지를 직접 옮긴다.

  ```bash
  docker save ghcr.io/minjae5024/webtoon-backend-lab/app:latest | ssh app-1 docker load
  ```

## 5. 로컬 예행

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
- `smoke`는 `load-data.sh small`로 적재한 뒤 복제와 쓰기 차단을 확인하고, 외부 사용자(172.31.250.50), 관리자 PC(172.31.250.99), VPC 안(10.10.1.41) 세 위치에서 경로 제한을 확인한다.
- 서버 사이의 네트워크 지연, ACG, NAT Gateway는 확인하지 못한다. 그것은 서버 예행에서 본다.
