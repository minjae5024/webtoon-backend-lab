# NCP 인프라 (Terraform)

`docs/design.md` 8장의 서버, 네트워크 구성을 만든다. 서버는 예행과 본 가동 때만 만들고, 끝나면 바로 반납한다.

## 구성

| 리소스 | 내용 |
|---|---|
| VPC | `10.10.0.0/16` |
| 서브넷 | 공개 `10.10.0.0/24` (edge-1), 사설 `10.10.1.0/24` (나머지 서버), NAT Gateway 전용 `10.10.2.0/24` |
| NAT Gateway | 사설 서브넷에서 나가는 요청만 처리한다 |
| ACG | edge: 80·443은 전체, 22는 `admin_cidrs`만. private: 22는 edge ACG에서만, 서비스 포트는 VPC 안에서만 |
| 서버 | 사설 IP를 고정한다. 첫 부팅 때 SSH 공개 키 등록, 비밀번호 로그인 차단, Docker 설치를 한다 |
| 공인 IP | edge-1에만 붙인다 |

| 서버 | 사설 IP | `rehearsal` | `main` | `load_test = true`일 때만 |
|---|---|---|---|---|
| edge-1 | 10.10.0.11 | s2-g3 | s2-g3 | |
| app-1 | 10.10.1.11 | s2-g3 | s2-g3 | |
| app-2, app-3 | 10.10.1.12, .13 | s2-g3 | s2-g3 | ✓ |
| db-1, db-2 | 10.10.1.21, .22 | s2-g3 | s4-g3 | |
| mid-1 | 10.10.1.31 | s2-g3 | s4-g3 | |
| load-1 | 10.10.1.41 | s2-g3 | s4-g3 | ✓ |
| kafka-1 ~ kafka-3 | 10.10.1.51 ~ .53 | s2-g3 | s2-g3 | `kafka_cluster = true`일 때만(실험 G1) |

## 준비

Terraform 1.6 이상과 SSH 키가 필요하다. NCP 액세스 키는 환경 변수로만 넣는다.

Windows에서는 WSL(Ubuntu) 안에서 실행한다. 배포 스크립트가 bash이기 때문이다. 아래를 지킨다.
- Terraform은 Linux용을 WSL에 따로 받는다.
- 저장소는 WSL 홈에 clone한다. `/mnt/c` 아래에서는 `chmod`가 먹지 않아 SSH 키와 `servers.env`의 권한이 깨진다.
- 비공개 저장소라 HTTPS clone이 인증을 기다린다. `gh auth login` 뒤에 `gh repo clone`을 쓰거나, Windows 쪽에 받아 둔 저장소에서 clone한다.
- 받은 뒤 `file infra/deploy/deploy.sh`에 CRLF가 없는지 확인한다.

교육기관처럼 바깥으로 나가는 TCP 22를 막는 네트워크에서는 공인 IP로 SSH가 되지 않는다(2026-11-24 예행, `docs/rehearsal/`). 그때는 아래 Tailscale을 쓴다.

### Tailscale로 접속하기 (22가 막힌 네트워크)

edge-1만 관리자의 Tailscale 네트워크에 넣는다. 사설 서버는 edge-1을 거쳐 들어간다. 근거는 [ADR 0015](../../docs/adr/0015-관리자-접속은-tailscale로-한다.md)에 있다.

1. (한 번만) Tailscale 정책에 태그와 접속 규칙을 넣는다. 사용자의 정책은 grants로 기기 사이를 좁혀 두었다. 그래서 규칙이 없으면 가입한 edge-1에도 닿지 않는다(2차 예행, `docs/rehearsal/2026-11-24-예행-2차.md`). 관리 콘솔의 Access controls에서 기존 `grants` 목록에 한 줄을 더하고 `tagOwners`를 둔다. edge-1은 태그 기기로 들어오고 `tag:serial`을 출발지로 하는 규칙은 없으므로, edge-1에서 다른 기기로는 연결을 시작할 수 없다.

   ```json
   "tagOwners": { "tag:serial": ["autogroup:admin"] },
   "grants": [
     // 기존 규칙은 그대로 둔다
     { "src": ["autogroup:member"], "dst": ["tag:serial"], "ip": ["tcp:22"] }
   ]
   ```

   `autogroup:member`는 사용자 계정의 기기 전부다. 특정 PC만 열려면 그 기기의 이름으로 바꾼다. 태그로 걸었으므로 edge-1을 새로 만들어도 규칙을 고칠 필요가 없다.

   정책 파일의 `tests`로 "사용자 계정 → `tag:serial:22` 허용", "`tag:serial` → 다른 기기 거부"를 검사해 두면 저장할 때 확인된다. `tests`의 출발지에는 `autogroup:member`를 쓸 수 없어 사용자 계정을 쓴다.

   2026-11-24에 이 정책을 넣었다(출발지 `autogroup:member`, `tests` 포함). 다시 할 필요는 없다.
2. 관리 콘솔의 Settings > Keys에서 인증 키(Generate auth key)를 만든다. edge-1을 새로 만들 때마다 새 키가 필요하다.
   - Reusable: 끔. 한 번만 쓴다
   - Ephemeral: 켬. 서버를 반납하면 네트워크에서 저절로 빠진다
   - Pre-approved: 기기 승인을 쓰는 네트워크면 켠다
   - Tags: `tag:serial`. 태그가 없으면 위 규칙에 걸리지 않는다
   - 만료: 1일
3. NCP 키와 같은 파일(예: WSL의 `~/.ncp-credentials`, 권한 600)에 넣는다.

   ```bash
   export TF_VAR_tailscale_auth_key=tskey-auth-...
   ```

4. `terraform apply` 뒤의 `ssh_config`는 edge-1을 Tailscale 이름(`serial-edge-1`)으로, 공인 IP를 `edge-1-public`으로 적는다. WSL에서는 MagicDNS 이름이 풀리지 않는다. `ssh_config`를 붙인 뒤 아래 스크립트로 `HostName`을 Tailscale IP로 바꾼다. Windows의 `tailscale.exe`에서 IP를 얻는다.

   ```bash
   infra/deploy/use-tailscale-ip.sh
   ```

   WSL에서 그 IP로도 닿지 않으면 WSL 안에도 Tailscale을 설치해 같은 네트워크에 넣는다. UDP가 막힌 네트워크에서는 중계(DERP)만 쓰므로 왕복 지연이 수십 ms 늘어난다(2차 예행에서 65~82ms).

```bash
export NCLOUD_ACCESS_KEY=...
export NCLOUD_SECRET_KEY=...
```

```bash
cp terraform.tfvars.example terraform.tfvars
```

`terraform.tfvars`의 `admin_cidrs`에 지금 쓰는 PC의 공인 IP를 넣는다.

```bash
curl -s https://checkip.amazonaws.com
```

## 실행

```bash
terraform init
```

```bash
terraform plan
```

plan 결과의 `estimated_hourly_cost_krw`가 서버, 부팅 디스크, NAT Gateway, 공인 IP의 시간당 요금 합계다. 부가세는 빠져 있다. 부팅 디스크는 `servers.tf`의 `disk_gb`(SSD, GB당 시간 0.16원)로 계산한다.

| 구성 | 시간당 요금 (부가세 별도) | 부팅 디스크 |
|---|---|---|
| `rehearsal` | 668.6원 | 200 GB |
| `main` | 1,034.6원 | 200 GB |
| `main` + `load_test = true` | 1,511.2원 | 260 GB |
| 위 + `kafka_cluster = true` | 1,870.6원 | 350 GB |

```bash
terraform apply
```

적용이 끝나면 출력된 SSH 설정을 붙여 넣는다. 사설 서버는 edge-1을 거쳐 접속한다.

```bash
terraform output -raw ssh_config >> ~/.ssh/config
```

```bash
ssh db-1 'tail -1 /var/log/serial-bootstrap.log'
```

`bootstrap done`이 나오면 Docker까지 설치된 것이다.

## 부하 테스트 서버 켜고 끄기

`terraform.tfvars`에서 `load_test`만 바꾸고 다시 적용한다. 상시 서버는 그대로 두고 app-2, app-3, load-1만 생기거나 사라진다.

부하 발생기가 먼저 한계에 닿으면 `load_spec = "s8-g3"`로 load-1만 키운다. Terraform이 load-1을 멈추고 사양을 바꾼 뒤 다시 켠다(제자리 변경). 서버, 디스크, IP, 호스트 키는 그대로다. s8-g3의 시간 요금은 481원이다(2026-11-26 요금 페이지).

디스크가 IOPS에 묶이면 `disk_gb = { db-1 = 1000 }`처럼 그 서버의 부팅 디스크를 키운다. SSD(CB1)는 GB당 3 IOPS(최소 100, 최대 16,000)이고 1,000GB 미만은 3,000 IOPS 버스트가 있다. 50GB는 기준 150 IOPS라 버스트를 다 쓰면 그 아래로 묶인다. Terraform이 서버를 멈추고 디스크를 키운 뒤 다시 켠다(제자리 변경, 프로바이더 4.0.6부터). 줄일 수는 없다.

```bash
terraform apply -var load_test=true
```

```bash
terraform apply -var load_test=false
```

## Kafka 브로커 3대 켜고 끄기 (실험 G1)

브로커 장애 때 메시지를 잃는지 보는 실험에만 쓴다. 하루(12시간)만 켜면 약 4,300원이다. 켠 동안 `load_test`도 켜 둔 상태여야 계산이 위 표와 맞는다.

```bash
terraform apply -var load_test=true -var kafka_cluster=true
```

```bash
terraform apply -var load_test=true -var kafka_cluster=false
```

## 반납

```bash
terraform destroy
```

끝나면 콘솔에서 서버, 스토리지, 공인 IP, NAT Gateway가 남아 있지 않은지 직접 확인한다. 서버를 정지만 하면 디스크 요금이 계속 나간다.

## 이미지 이름 확인

기본값은 `ubuntu-24.04-base`(KVM)다. plan이 "서버 이미지를 찾지 못했다"며 멈추면 콘솔의 서버 생성 화면에서 이미지 이름을 확인해 `server_image_name`에 넣거나, 이미지 번호를 `server_image_number`에 직접 넣는다.

## 테스트

실제 NCP를 호출하지 않는 가짜 프로바이더로 단계별 서버 구성, 사양, 요금 계산, ACG 규칙을 확인한다.

```bash
terraform init -backend=false && terraform test
```

## 주의

- 상태 파일(`terraform.tfstate`)에는 NCP 로그인 키의 개인 키가 들어간다. git에서 제외되어 있으니 PC 밖으로 옮기지 않는다.
- 예행과 본 가동 사이에는 `terraform destroy`로 전부 반납한다. `stage`만 바꿔 다시 적용하면 서버 사양 변경으로 서버가 다시 만들어질 수 있다.
