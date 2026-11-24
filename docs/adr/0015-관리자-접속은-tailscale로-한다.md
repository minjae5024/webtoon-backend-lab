# ADR 0015. 관리자 접속은 edge-1을 Tailscale 네트워크에 넣어서 한다

- 상태: 확정 (2026-11-24, 사용자 결정)
- 관련: `infra/terraform/servers.tf`, `templates/bootstrap.sh.tftpl`, `outputs.tf`, ADR 0002, `docs/rehearsal/2026-11-24-예행-중단.md`

## 맥락

- 11/24 예행에서 서버 5대를 만들고도 SSH로 접속하지 못했다. PC가 있던 교육기관 네트워크는 바깥으로 80, 443, 8080만 허용한다.
- 클라우드 세션도 서버에 SSH로 닿을 수 없다. 바깥으로 443만 나가고, 그것도 프록시가 HTTPS로 다룬다(시험 결과는 예행 기록에 있다).
- 사용자는 평일에 교육기관에서 작업하는 시간이 많다. 본 가동(11/26 저녁 ~ 11/29 정오) 중에도 거기서 접속할 수 있어야 한다.
- 사용자는 이미 홈서버 접속에 Tailscale을 쓰고 있다.

## 결정

- edge-1만 첫 부팅 때 사용자의 Tailscale 네트워크에 들어간다(`tailscale up --auth-key ... --hostname serial-edge-1`).
- PC는 Tailscale로 edge-1에 SSH 한다. 사설 서버는 지금처럼 edge-1을 거쳐(ProxyJump) 22로 들어간다.
- 인증 키는 한 번만 쓰는 임시(ephemeral) 키를 쓴다. `TF_VAR_tailscale_auth_key` 환경 변수로만 넘긴다. 키는 edge 전용 init 스크립트에만 들어가고, 사설 서버의 init 스크립트에는 들어가지 않는다.
- 키를 주지 않으면 이전과 같이 공인 IP로 SSH 한다. 공인 22는 `admin_cidrs`에만 여는 것을 그대로 두어, SSH가 열린 네트워크에서는 `edge-1-public`으로 들어갈 수 있다.

## 검토한 대안

| 대안 | 선택하지 않은 이유 |
|---|---|
| edge-1 sshd를 8080에도 띄우기 | 교육기관에서는 되지만 다른 네트워크가 8080도 막으면 같은 문제가 생긴다. Ubuntu 24.04는 소켓 활성화(`ssh.socket`)라 포트 추가에 systemd 설정도 바꿔야 한다 |
| GitHub Actions를 실행기로 쓰기 | 클라우드 세션이 직접 배포할 수 있게 된다. 하지만 GitHub 실행기 IP 대역이 너무 넓어 edge-1의 SSH를 인터넷 전체에 열어야 하고, SSH 개인 키와 `servers.env`를 Actions 비밀 값으로 옮겨야 한다 |
| SSH가 열린 네트워크에서만 작업 | 코드는 그대로지만 본 가동 중 교육기관에서는 서버에 손을 쓸 수 없다. 측정과 장애 주입 일정이 사용자의 위치에 묶인다 |
| 모든 서버를 Tailscale에 넣기, edge-1을 서브넷 라우터로 쓰기 | 서버마다 키가 필요하거나 경로 승인이 필요하다. 사설 서버는 edge-1을 거치면 충분하다 |

## 결과

- PC가 어느 네트워크에 있든 Tailscale만 되면 접속한다. Tailscale은 직접 연결이 막히면 443의 중계(DERP)를 쓴다.
- 치르는 것
  - 인증 키가 NCP의 init 스크립트 리소스와 Terraform 상태 파일에 남는다. 한 번만 쓰는 키라 서버가 쓴 뒤에는 다시 쓸 수 없다. edge-1을 새로 만들 때마다 새 키가 필요하다.
  - edge-1이 사용자의 Tailscale 네트워크의 기기가 된다. 처음에는 사용자의 정책을 기본 정책(모두 허용)으로 보고 "edge-1이 다른 기기로 연결을 시작할 수 있다"는 위험을 적었다. 2차 예행에서 확인해 보니 실제 정책은 grants로 기기 사이를 좁혀 둔 정책이었다. 그래서 PC에서 edge-1로 가는 규칙도 없어 접속이 막혔다.
  - 그래서 인증 키에 `tag:serial`을 붙여 edge-1을 태그 기기로 넣고, 정책에 "사용자 기기 → `tag:serial` 22번" grant를 한 번 넣는다(`infra/terraform/README.md`). `tag:serial`을 출발지로 하는 규칙은 두지 않으므로 edge-1에서 다른 기기로는 연결을 시작할 수 없다. 태그로 걸었으므로 edge-1을 새로 만들어도 규칙을 고치지 않는다.
  - 2026-11-24에 PC 세션이 사용자 승인으로 정책을 바꿨다. 출발지는 사용자가 `autogroup:member`(사용자 계정의 모든 기기)로 골랐다. 사용자의 다른 기기(홈서버 포함)에서도 edge-1의 22번으로 들어갈 수 있다. SSH는 키 인증이라 키가 없는 기기는 들어오지 못한다. 정책 파일의 `tests`에 "사용자 계정 → `tag:serial:22` 허용", "`tag:serial` → 홈서버 22번 거부"를 넣었고, 저장할 때 통과했다.
  - WSL에서는 MagicDNS 이름이 풀리지 않는다(2차 예행). `infra/deploy/use-tailscale-ip.sh`가 `HostName`을 Tailscale IP로 바꾼다.
  - UDP가 막힌 네트워크에서는 중계(DERP)만 써서 왕복 지연이 늘어난다(2차 예행에서 65~82ms). SSH와 배포에는 문제가 없었다. 부하 테스트는 VPC 안의 load-1에서 하므로 이 지연이 측정에 들어가지 않는다.
- 다시 볼 조건: Tailscale 연결이 측정에 끼어들 만큼 느리거나 불안정하면, SSH가 열린 네트워크에서 `edge-1-public`으로 작업한다.
