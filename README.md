# webtoon-backend-lab

가상의 연재형 콘텐츠 플랫폼 백엔드. 정시 공개 트래픽, 조회수 집계, 유료 회차 구매의 세 문제를 측정하고 개선한 기록을 남기는 것이 목적이다.

- 전체 설계: [docs/design.md](docs/design.md)
- 설계 결정: [docs/adr/](docs/adr/)
- AI 활용 기록: [docs/ai-log.md](docs/ai-log.md)

## 로컬 실행

Java 21과 Docker가 필요하다.

`.env.example`을 `.env`로 복사하고 로컬 DB 비밀번호를 정해 넣는다. `.env`는 git에서 제외되어 있다.

```bash
cp .env.example .env
```

```bash
docker compose --env-file .env -f infra/compose/local/docker-compose.yml up -d --wait
```

```bash
cd app && ./gradlew bootRun
```

```bash
curl localhost:8080/actuator/health
```

앱이 뜰 때 Flyway가 스키마를 만든다. 앱은 저장소 루트의 `.env`에서 `DB_PASSWORD`를 읽는다. 서버에서는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` 환경 변수로 넣는다.

## 테스트

```bash
cd app && ./gradlew build
```

통합 테스트는 Testcontainers로 MySQL 8.4 컨테이너를 띄운다. Docker 데몬이 실행 중이어야 한다.

## 디렉터리

| 경로 | 내용 |
|---|---|
| `app/` | Spring Boot 애플리케이션 |
| `infra/compose/local/` | 로컬 개발용 Docker Compose |
| `docs/` | 설계 문서, ADR, 기록 |
