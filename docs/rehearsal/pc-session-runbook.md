# PC 세션 예행 절차

사용자 PC(Windows)에서 도는 Claude 세션이 서버 예행이나 본 가동 준비를 할 때 따르는 절차다. 역할은 이렇게 나눈다.

- PC 세션: Terraform, SSH, 배포 스크립트 실행처럼 PC에서만 할 수 있는 일을 하고, 결과를 클라우드 세션에 보고한다.
- 클라우드 세션: 설계, 코드, 문서를 맡고 고칠 것은 PR로 반영한다.

보고할 클라우드 세션의 ID는 사용자가 붙여 넣는 프롬프트에 있다.

## 먼저 읽을 것

- `CLAUDE.md` (6. 작업 규칙, 7. 환경 정보, 10. 다음 할 일)
- `infra/terraform/README.md` (특히 "Tailscale로 접속하기"), `infra/deploy/README.md`
- `docs/design.md` 8.1(서버 구성), 8.4(예산)
- 지난 예행 기록: `docs/rehearsal/`

## 반드시 지킬 것

1. **비용**: 예행은 서버 5대(s2-g3)로 시간당 668.6원(부가세 별도), 6시간이면 약 4,000원이다.
   - `terraform plan -out=rehearsal.tfplan`의 결과(생성할 리소스 수, `estimated_hourly_cost_krw`)를 사용자에게 보여 주고, 명시적으로 승인받은 뒤 `terraform apply rehearsal.tfplan`을 실행한다.
   - 반납도 `terraform plan -destroy -out=destroy.tfplan`을 보여 주고 승인받은 뒤 `terraform apply destroy.tfplan`으로 한다.
2. **비밀 값**: NCP 키와 Tailscale 인증 키는 사용자가 WSL의 `~/.ncp-credentials`(권한 600)에 넣는다.
   - 넣을 값: `NCLOUD_ACCESS_KEY`, `NCLOUD_SECRET_KEY`, `TF_VAR_tailscale_auth_key`
   - 명령마다 `source ~/.ncp-credentials && terraform ...`으로만 쓴다.
   - 이 파일의 내용을 출력하거나 보여 주지 않는다.
   - 출력하지도 보고에 넣지도 않는 것:
     - `servers.env`, `terraform.tfstate`, `*.tfplan`, `.env`의 값
     - GHCR 토큰
     - 사용자의 공인 IP
     - Tailscale IP
3. **저장소**: 커밋과 푸시를 하지 않는다. 진행하는 데 꼭 필요한 수정은 로컬에서만 하고, diff와 이유를 보고에 넣는다.
4. **수치를 꾸미지 않는다**: 시간과 결과는 실제 출력에서 옮긴다. 확인하지 못한 것은 확인하지 못했다고 쓴다.

## 실행 환경

- 모든 명령은 WSL(Ubuntu) 안에서 실행한다(예: `wsl -e bash -lc '...'`).
- 저장소는 WSL의 `~/webtoon-backend-lab`다. 최신으로 받는 순서는 이렇다. WSL에서는 GitHub 인증이 없으므로 Windows 쪽 저장소를 거친다.
  1. Windows 쪽 저장소에서 `git pull`
  2. WSL 저장소에서 `git pull`
  3. `git log --oneline -1`이 2차 예행 수정 PR(#26) 이후인지 확인한다.
- `file infra/deploy/deploy.sh`에 CRLF가 없어야 한다.
- 이미 준비된 것(1차 예행):
  - `~/.local/bin/terraform`(1.17.2, Linux)
  - `~/.ssh/id_ed25519`(암호 없음)
  - `~/.ncp-credentials`
  - `~/.ssh/config`의 `StrictHostKeyChecking accept-new` 블록(`Host edge-1 app-* db-* mid-1 load-1 kafka-*`)
- 네트워크가 바뀌면 다시 맞출 것: `infra/terraform/terraform.tfvars`의 `admin_cidrs`와 `infra/deploy/servers.env`의 `ADMIN_CIDRS`. 지금 PC의 공인 IP로 맞추고, 사용자에게 직접 고쳐 달라고 한다.
- 이 세션의 Remote Control을 켜 둔다. 꺼져 있으면 중간 보고를 보내지 못한다.

## 순서

`infra/deploy/README.md`와 같다. 단계마다 시작·끝 시각을 기록한다.

1. Tailscale을 준비한다(`infra/terraform/README.md`의 "Tailscale로 접속하기").
   - Tailscale 정책의 `tag:serial` 22번 grant는 2026-11-24에 넣었다(ADR 0015). 다시 넣지 않는다. 접속이 안 되면 정책이 바뀌지 않았는지만 사용자에게 확인한다.
   - 사용자에게 `tag:serial`을 붙인 인증 키를 새로 만들어 `~/.ncp-credentials`의 `TF_VAR_tailscale_auth_key`에 넣어 달라고 한다. 한 번만 쓰는 임시 키이고, edge-1을 새로 만들 때마다 새 키가 필요하다.
2. `infra/terraform`에서 다음을 실행한다.
   - `terraform init`
   - `terraform plan -out=rehearsal.tfplan`. plan에 `ncloud_init_script.edge`가 있는지 본다. 없으면 키가 넘어가지 않은 것이다.
   - 사용자 승인을 받는다.
   - `terraform apply rehearsal.tfplan`
3. `terraform output -raw ssh_config >> ~/.ssh/config`. 같은 이름의 블록이 이미 있으면 지우고 붙인다.
4. edge-1이 Tailscale에 들어왔는지 본다. 첫 부팅 스크립트가 끝나야 하므로 몇 분 걸린다.
   - Windows: `"/mnt/c/Program Files/Tailscale/tailscale.exe" status`에 `serial-edge-1`이 보여야 한다.
   - WSL에서는 MagicDNS 이름이 풀리지 않는다. `infra/deploy/use-tailscale-ip.sh`로 `HostName`을 Tailscale IP로 바꾼다.
   - `ssh edge-1 true`가 되면 다음으로 간다. 안 되면 정책의 grant부터 의심한다. 2차 예행에서는 TSMP ping만 되고 TCP는 버려졌다.
   - 그 IP로도 닿지 않으면 사용자에게 알리고, WSL 안에 Tailscale을 설치할지 묻는다.
5. 다섯 대(`edge-1 app-1 db-1 db-2 mid-1`) 모두 `/var/log/serial-bootstrap.log`의 마지막 줄이 `bootstrap done`인지 본다.
6. 저장소 루트에서 `infra/deploy/gen-secrets.sh`를 실행한다. 이미 있는 값은 그대로 둔다. `GHCR_TOKEN`이 만료됐으면 사용자에게 새로 넣어 달라고 한다.
7. 아래 순서로 배포한다. 앞 단계가 성공해야 다음으로 간다. `deploy.sh`는 healthcheck가 통과할 때까지 기다리고, `setup-replication.sh`는 MySQL이 응답할 때까지 기다린다(#25).
   1. `deploy.sh mid`
   2. `deploy.sh db-primary`
   3. `deploy.sh db-replica`
   4. `setup-replication.sh`
   5. `deploy.sh app`. `ssh app-1 curl -s http://10.10.1.11:8080/actuator/health`가 UP이 될 때까지 기다린다.
   6. `time infra/deploy/load-data.sh full`
   7. `deploy.sh edge`
   8. `deploy.sh agent`
8. 확인한다.
   - 외부: `curl -s "http://<edge 공인 IP>/series?size=2"`
   - 사용자에게 휴대폰 LTE 등 관리자 IP가 아닌 곳에서 확인을 부탁한다. `/series`는 200, `/episodes/1`은 403이어야 한다.
   - 복제: db-2의 `SHOW REPLICA STATUS`(IO·SQL Running, `Seconds_Behind_Source`). 원본과 복제본의 `SELECT COUNT(*) FROM member`.
   - 지표·로그: `infra/deploy/check-monitoring.sh`. Prometheus 수집 대상(모든 서버의 node 포함), Loki, Grafana 데이터 소스, 대시보드 질의를 한 번에 본다. 예행에는 load-1, app-2, app-3이 없어야 정상이다.
   - 서버별 로그 줄 수: `ssh edge-1 "curl -sG http://10.10.0.11:3100/loki/api/v1/query --data-urlencode 'query=sum by (host) (count_over_time({role=~\".+\"}[10m]))'"`. 다섯 서버 모두 로그가 있어야 한다.
   - 서버마다 `df -h /`, `free -m`, `docker ps --format '{{.Names}} {{.Status}}'`를 본다. 재시작을 반복하는 컨테이너가 없어야 한다.
   - (선택) 사용자에게 `ssh -N -L 3000:127.0.0.1:3000 edge-1`로 Grafana 대시보드를 열어 보게 한다.
9. 보고(아래 형식)를 클라우드 세션에 보낸다.
10. 사용자 승인을 받고 반납한다. 그 뒤에 할 일:
    - `ssh-keygen -R`로 이번 서버들의 호스트 키를 지운다. 대상은 `edge-1` 이름, 사설 IP 다섯 개, edge 공인 IP, Tailscale 이름이다.
    - `~/.ssh/config`에서 이번에 붙인 블록을 지운다. `accept-new` 블록은 남긴다.
    - Tailscale 관리 콘솔에서 `serial-edge-1`이 빠졌는지 본다. 임시 키라 잠시 뒤 저절로 빠진다.
    - 사용자에게 NCP 콘솔에서 서버, 스토리지, 공인 IP, NAT Gateway, 서버 이미지가 남지 않았는지 확인을 부탁한다.

## 문제가 생기면

- 실패한 단계에서 멈추고, 오류 출력과 해당 서버의 상태를 모은다(비밀 값은 빼고). 상태는 `ssh <서버> 'cd /opt/serial/<역할> && docker compose ps && docker compose logs --tail 80'`로 본다.
- Tailscale 가입이 안 되면 edge-1의 `/var/log/serial-bootstrap.log`를 본다. 공인 22가 열린 네트워크라면 `ssh edge-1-public`으로 들어갈 수 있다. 원인으로 흔한 것은 다음과 같다.
  - 키가 이미 쓰였거나 만료됐다.
  - 기기 승인이 켜져 있는데 키가 Pre-approved가 아니다.
- 일시적인 오류(네트워크, apt 잠금)는 한 번 다시 시도한다.
- Docker Hub가 429를 돌려주면 사용자에게 알린다. 해당 서버에서 사용자 계정으로 `docker login`을 하게 한 뒤 다시 시도한다.
- 스크립트나 설정 자체의 문제는 로컬에서 고쳐 진행할 수 있다. diff와 이유를 기록한다.
- 막힌 채로 1시간이 지나면 지금까지의 보고를 보내고, 서버를 유지할지 반납할지 사용자에게 묻는다. 서버는 켜져 있는 동안 계속 과금된다.

## 보고

- 클라우드 세션에 메시지로 보낸다.
  - 중간 보고는 세 번, 짧게: apply 완료, 배포 완료, 확인 완료.
  - 최종 보고는 아래 형식으로 보낸다.
- 보낼 수 없으면 저장소 루트에 `rehearsal-report.md`로 남기고(커밋하지 않음), 사용자에게 내용을 클라우드 세션에 붙여 달라고 한다.

```
## 예행 보고 (YYYY-MM-DD)

- 시각(KST): apply 시작 ~ destroy 끝, 서버가 켜져 있던 시간
- 커밋: git rev-parse --short HEAD
- plan: 생성 리소스 수, estimated_hourly_cost_krw

### 단계별 결과
| 단계 | 결과 | 걸린 시간 | 비고 |
|---|---|---|---|
(terraform apply, Tailscale 가입, bootstrap, mid, db-primary, db-replica, setup-replication, app, load-data full, edge, agent, destroy)

### 확인 결과
- Tailscale: 가입까지 걸린 시간, 접속 경로(이름 또는 IP, WSL에서 되었는지)
- 복제: IO/SQL Running, Seconds_Behind_Source, 원본/복제본 회원 수
- 적재: 무결성 점검 결과(load.sh 출력의 0이 아닌 항목), 생성·적재 시간
- 경로 제한: 외부 /series, /episodes/1 결과(관리자 IP가 아닌 곳에서)
- Prometheus 수집 대상: up/down 목록과 down의 lastError
- Loki: 서버별 로그 줄 수
- 서버별 디스크(df -h /)와 메모리(free -m) 사용량, 재시작한 컨테이너

### 문제와 조치
| 문제 | 원인 | 조치 (로컬 수정이면 diff) | 본 가동 전에 고칠 것 |
|---|---|---|---|

### 반납 확인
- terraform destroy 결과, Tailscale에서 빠졌는지, NCP 콘솔에서 남은 리소스 확인 결과(사용자 확인)
```

## 본 가동에서는

- 실험 순서와 시간표는 `docs/experiment-plan.md`를 따른다.
- 실험 하나가 끝날 때마다 `docs/experiments/README.md`의 "PC 세션이 실험마다 보고할 것" 형식으로 클라우드 세션에 보낸다.
- 서버를 만들기 전에 예상 비용을 사용자에게 말하고 확인을 받는다. 계획은 증설 서버를 계속 켜 두는 것이라 예행 때보다 시간당 요금이 높다.
