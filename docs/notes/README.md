# 기술 메모

기술마다 한 장이다. 왜 썼는지, 내부 동작, 비슷한 기술과의 차이, 본 가동에서 본 것, 면접에서 받을 질문과 답의 뼈대를 적는다. 면접은 쓴 기술의 내부 동작과 비슷한 기술과의 차이를 묻는다(CLAUDE.md 2). 답에는 이 프로젝트에서 잰 값을 붙인다.

## 색인

| 기술 | 메모 | 어디에 썼나 | 근거가 되는 실험 | 먼저 준비할 질문 |
|---|---|---|---|---|
| Redis | [redis.md](redis.md) | 정시 공개 캐시, 조회수 집계, 분산 락, 순위 | A1, A2, C3, D1, D2 | 캐시가 한꺼번에 비는 순간을 막는 방법 비교 |
| MySQL InnoDB 락 | [mysql-innodb-locks.md](mysql-innodb-locks.md) | 유료 구매의 차감 방식, 스키마 변경 | A3, H4, F1, incidents/01 | 조건부 차감과 비관적 락의 차이 |
| MySQL 복제 | [mysql-replication.md](mysql-replication.md) | 읽기 분산, 반동기, 승격 | C1, H1, H2, D5, D7 | 복제본에서 읽을 때의 문제, 비동기와 반동기 |
| Spring Batch | [spring-batch.md](spring-batch.md) | 조회수 버킷 반영, 좋아요 대조 | A2, C2, M3 | 반쯤 하다 죽으면, 두 대에서 두 번 돌지 않게 |
| 커넥션 풀과 스레드 | [connection-pool-and-threads.md](connection-pool-and-threads.md) | HikariCP, Tomcat, 가상 스레드 | B2, B3, D7, M1, incidents/01 | DB 하나가 죽었는데 왜 다른 요청까지 실패했나 |
| nginx | [nginx.md](nginx.md) | 입구: 분배, 장애 판단, 요청 제한, 캐시 | A0, B4, D6, E1, M4, H6 | 라운드 로빈과 least_conn, 왜 POST만 실패했나 |
| Kafka | [kafka.md](kafka.md) | 새 회차 알림(아웃박스, 분배, DLQ) | G1, G2, G5, M3, D3 | acks=1과 all, 소비가 느리면 왜 같은 메시지를 다시 받나 |
| RabbitMQ | [rabbitmq.md](rabbitmq.md) | 알림 발송 경로 비교 | G5 | Kafka와의 차이 |
| Resilience4j | [resilience4j.md](resilience4j.md) | LLM 댓글 판별의 서킷 브레이커 | D4 | 외부 API가 느릴 때 서비스를 지키는 방법 |
| pgvector | [pgvector.md](pgvector.md) | 분위기 검색 | - | HNSW와 IVFFlat |
| k6 | [k6.md](k6.md) | 부하 테스트 | 전체 | 열린 모델과 닫힌 모델, 제때 못 보낸 요청 |
| Prometheus, Loki | [prometheus-loki.md](prometheus-loki.md) | 지표와 로그, 백업과 다시 띄우기 | 전체 | rate와 histogram_quantile의 함정 |
| Terraform | [terraform.md](terraform.md) | NCP 서버 생성·증설·반납 | - | state와 plan |

1차로 위의 여섯(Redis, InnoDB 락, 복제, Spring Batch, 커넥션 풀과 스레드, nginx)에 본 가동의 결과와 질문을 붙였다. 나머지는 본 가동 전에 쓴 그대로이고 같은 형식으로 고친다.

## 준비하는 순서

1. 핵심 세 문제의 기술: Redis(캐시, 집계), InnoDB 락(구매), Spring Batch(반영). 지원서의 문장이 여기서 나온다.
2. 장애가 번진 길: 커넥션 풀과 스레드, nginx, 복제. "왜 그 요청까지 실패했나"를 이 세 메모로 설명한다.
3. 메시지: Kafka와 RabbitMQ의 차이, 멱등 적재.
4. 나머지(Resilience4j, pgvector, k6, Prometheus·Loki, Terraform)는 쓴 이유와 대안 정도를 말할 수 있게 한다.

## 답할 때의 원칙

- 잰 값과 추정을 나눠 말한다. 기록에 "추정"이라고 적은 것은 면접에서도 추정이라고 말한다.
- 가설이 틀린 곳을 먼저 말한다. 틀린 이유를 설명할 수 있는 것이 내부 동작을 아는 근거다(예: `acks=1`에서도 유실이 없었다, 느린 서버가 라운드 로빈에서 오히려 덜 받았다).
- 모르는 것은 모른다고 하고, 확인할 방법(지표 이름, 실험)을 말한다.
