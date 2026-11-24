# ADR 0012. 배포는 역할별 Compose와 SSH 스크립트로 하고, 이미지는 CI가 GHCR에 올린다

- 상태: 확정 (2026-11-23)
- 관련: `app/Dockerfile`, `infra/compose/`, `infra/deploy/`, `.github/workflows/ci.yml`, `docs/design.md` 8.3
- 갱신 (2026-11-24): 아래 맥락과 대안의 "크레딧 적용 여부를 모른다"는 이후 적용 대상으로 확인됐다. 결정은 바뀌지 않는다. 이유는 ADR 0014에 있다.

## 맥락

- 서버는 예행(약 6시간)과 본 가동(약 66시간) 두 번만 만들고, 두 번 다 끝나면 반납한다. 반납 뒤에는 홈서버로 옮긴다.
- 서버는 5대이고, 부하 테스트 때만 8대가 된다. 역할마다 띄울 것이 정해져 있다. (`docs/design.md` 8.1)
- 관리형 DB, 로드밸런서, Kubernetes가 크레딧 적용 대상인지 확인하지 못했다. 저장소는 전부 서버에 직접 설치한다.
- 사설 서브넷 서버에는 `edge-1`을 거친 SSH로만 들어간다. NCP 비밀 키는 사용자 PC에만 있다.

## 결정

- **서버 역할마다 Compose 파일 하나**를 둔다(`infra/compose/<역할>/`). 다른 서버의 주소는 Terraform이 고정한 사설 IP를 그대로 쓴다.
- **사용자 PC에서 `infra/deploy/deploy.sh <역할>`을 실행한다.**
  - 역할의 디렉터리를 tar로 묶어 SSH로 서버의 `/opt/serial/<역할>`에 푼다.
  - 그 역할에 필요한 비밀 값만 골라 서버에 `.env`(권한 600)로 쓴다.
  - `docker compose pull && up -d`로 띄운다.
- **비밀 값은 PC의 `infra/deploy/servers.env` 한 곳에 둔다.** git에서 빠져 있고, `gen-secrets.sh`가 비어 있는 비밀번호를 무작위 값으로 채운다.
- **앱 이미지는 CI가 만든다.** PR에서는 Dockerfile 빌드만 확인하고, main에 병합되면 GHCR에 `latest`와 커밋 해시 태그로 올린다.
- **복제 연결은 `setup-replication.sh`가 한다.** GTID 자동 위치를 쓰고, 복제본은 비어 있는 상태에서 원본의 처음부터 따라간다.
- **서버를 만들기 전에 같은 스크립트를 로컬 Docker로 돌려 본다**(`infra/deploy/rehearsal/run.sh`). 서버의 고정 IP를 그대로 가진 Docker 네트워크를 만들고, ssh는 로컬 실행으로 바꾼다.

## 검토한 대안

| 대안 | 선택하지 않은 이유 |
|---|---|
| NCP Kubernetes Service | 크레딧 적용 여부를 모른다. 66시간을 쓰려고 매니페스트, 인그레스, 스토리지 클래스를 새로 만드는 비용이 크다. 측정에 끼어드는 층(kube-proxy, CNI)도 늘어난다 |
| Ansible | 역할마다 하는 일이 "파일 복사, 환경 파일 쓰기, compose up"이다. 도구와 인벤토리를 더할 만큼 복잡하지 않다. 서버를 계속 운영한다면 멱등한 설정 관리를 위해 다시 볼 만하다 |
| 서버에서 직접 빌드 | 앱 서버마다 JDK와 Gradle 캐시가 필요하다. 빌드가 측정 중인 서버의 CPU를 쓴다. 서버마다 같은 커밋을 빌드했는지 보장하기도 어렵다 |
| NCP Container Registry | Object Storage에 저장되는데, 그 과금과 크레딧 적용 여부를 확인하지 못했다 |
| 서버에 GitHub Actions 자체 실행기 | 반납하면 실행기도 사라지고, 홈서버는 사용자 PC에서만 접속된다. 같은 스크립트를 홈서버 이전에도 쓰려면 PC에서 실행하는 편이 낫다 |

## 결과

- 배포 순서가 정해져 있다: mid → db-primary → db-replica → 복제 연결 → app(Flyway가 스키마를 만든다) → 데이터 적재 → edge. 순서는 `infra/deploy/README.md`에 있다.
- 앱 서버를 다시 띄우는 동안 그 서버는 요청을 받지 못한다. 앱 서버가 여러 대면 nginx가 실패한 서버를 잠시 빼고(`max_fails`) 나머지로 보낸다. 앱 서버가 한 대일 때는 잠깐 끊긴다. 무중단 배포는 범위 밖이다.
- 저장소가 비공개라 GHCR 이미지도 비공개다. 서버가 이미지를 받으려면 `read:packages` 권한의 토큰이 필요하다. 토큰이 없으면 PC에서 `docker save | ssh app-1 docker load`로 옮길 수 있다.
- 로컬 예행에서 실제 서버였다면 시간을 쓰며 찾았을 문제 두 가지를 먼저 찾았다. 둘 다 고쳤고 `docs/notes/mysql-replication.md`에 적었다.
  - 복제본 설정에 `super_read_only`를 켜 두면 MySQL 이미지의 첫 초기화가 root 비밀번호를 설정하지 못하고 멈춘다.
  - 원본의 초기화가 앱 계정 생성을 바이너리 로그에 남기므로, 복제본이 같은 계정을 미리 만들면 복제가 `CREATE USER`에서 멈춘다.
- 남은 한계
  - 서버 주소를 Compose 파일에 그대로 적었다. Terraform이 IP를 바꾸면 Compose도 고쳐야 한다. 서버 수가 적고 IP가 고정이라 받아들인다.
  - 로컬 예행은 한 장비에서 돌아가므로 서버 사이의 네트워크 지연, ACG, NAT Gateway는 확인하지 못한다. 그것은 서버 예행에서 본다.
