# 성능 그래프

본 가동(2026-11-26 ~ 11-29)에서 잰 값을 그린 그래프다. 값은 모두 기록 문서에서 그대로 옮겼고, 그림마다 출처를 적었다.
그림 아래 표가 같은 값이다.

- 이 파일과 SVG는 `tools/graphs/build.py`가 만든다. 손으로 고치지 않는다.
- 값을 바꾸려면 기록을 먼저 고치고 `tools/graphs/charts.py`를 맞춘다. 테스트가 기록과 그래프의 값이 같은지 본다.
- 측정 조건(서버 사양, 데이터, 시나리오)은 각 기록에 있다.

## 정시 공개: 새 회차가 보이기까지

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="a1-visibility-dark.svg">
  <img src="a1-visibility.svg" alt="정시 공개: 새 회차가 보이기까지" width="720">
</picture>

정각 재현(회차 101개 공개, 초당 7,000건 급증)을 방식마다 4 ~ 6번 잰 중앙값. 가로축은 로그 눈금이다. TTL과 분산 락은 TTL(약 55초)이 끝날 때까지 공개 전 목록을 돌려줬다.

| 항목 | 중앙값 |
|---|---|
| 캐시 없음 (none) | 48 ms |
| TTL (ttl) | 54,986 ms |
| 분산 락 (lock) | 54,996 ms |
| 공개 구간 키 + 사전 적재 | 122 ms |
| 입구 1초 캐시 (H6) | 161 ms |

출처: [docs/problems/01-정시-공개-트래픽.md](../../docs/problems/01-정시-공개-트래픽.md)

## 정시 공개: 응답 시간 p95

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="a1-p95-dark.svg">
  <img src="a1-p95.svg" alt="정시 공개: 응답 시간 p95" width="720">
</picture>

같은 정각 재현. 점은 중앙값, 선은 가장 짧은 값 ~ 긴 값. 가로축은 로그 눈금이다. 캐시가 없으면 공개 순간 복제본 질의가 약 170배로 뛰어 풀이 바닥났다.

| 항목 | 중앙값 | 가장 작은 값 ~ 큰 값 |
|---|---|---|
| 캐시 없음 (none) | 2,373.7 ms | 816.1 ~ 2,668.6 ms |
| TTL (ttl) | 70.5 ms | 37.7 ~ 158.6 ms |
| 분산 락 (lock) | 68.3 ms | 48.4 ~ 114.6 ms |
| 공개 구간 키 + 사전 적재 | 71.2 ms | 43.7 ~ 128.7 ms |
| 입구 1초 캐시 (H6) | 13.4 ms | 12.1 ~ 13.8 ms |

출처: [docs/problems/01-정시-공개-트래픽.md](../../docs/problems/01-정시-공개-트래픽.md)

## 조회수: 초당 8,000건을 넣었을 때 처리량

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="a2-views-dark.svg">
  <img src="a2-views.svg" alt="조회수: 초당 8,000건을 넣었을 때 처리량" width="720">
</picture>

조회수를 매번 UPDATE하는 방식과 모아서 반영하는 두 방식. 방식마다 6 ~ 8번 잰 중앙값(건/초). Redis 버킷의 p95는 23.2 ms, 매번 UPDATE는 1,672.1 ms였다.

| 항목 | 값 |
|---|---|
| 매번 UPDATE (direct) | 3,462 |
| Redis 버킷 + 배치 (redis) | 7,964 |
| 앱 메모리 (memory) | 7,902 |

출처: [docs/problems/02-조회수-좋아요-집계.md](../../docs/problems/02-조회수-좋아요-집계.md)

## 유료 구매: 한 지갑에 몰릴 때 응답 시간 p95

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="a3-purchase-dark.svg">
  <img src="a3-purchase.svg" alt="유료 구매: 한 지갑에 몰릴 때 응답 시간 p95" width="720">
</picture>

같은 지갑에 구매가 동시에 몰리는 경합 시나리오. 방식마다 6 ~ 7번, 점은 중앙값, 선은 범위. 제어 없음은 빠르지만 잔액보다 약 21,000건을 더 팔았다.

| 항목 | 중앙값 | 가장 작은 값 ~ 큰 값 |
|---|---|---|
| 제어 없음 (none) | 403.8 ms | 388.2 ~ 426.4 |
| 비관적 락 | 192.3 ms | 170.4 ~ 210.5 |
| 낙관적 락 | 698.0 ms | 666.7 ~ 768.6 |
| 조건부 차감 | 209.1 ms | 198.3 ~ 227.4 |

출처: [docs/problems/03-유료-회차-구매.md](../../docs/problems/03-유료-회차-구매.md)

## 앱 서버 수와 한계 처리량

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="b1-scaling-dark.svg">
  <img src="b1-scaling.svg" alt="앱 서버 수와 한계 처리량" width="720">
</picture>

부하를 단계마다 올리며 p95가 1초를 넘기 직전 단계의 처리량. 1·2대는 B1의 ramp(초당 2,000 ~ 10,800건), 3대는 A0 6차의 ramp(6,000 ~ 11,500건)다. 1·2대는 앱 CPU가, 3대는 원본 커넥션 풀이 먼저 찼다.

| | 측정 | 1대 × 대수 (계산) |
|---|---|---|
| 1대 | 3,414 | 3,414 |
| 2대 | 6,772 | 6,828 |
| 3대 | 9,875 | 10,242 |

출처: [docs/experiments/B1-앱-서버-수.md](../../docs/experiments/B1-앱-서버-수.md)

## 커넥션 풀 크기와 처리량

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="b2-pool-dark.svg">
  <img src="b2-pool.svg" alt="커넥션 풀 크기와 처리량" width="720">
</picture>

앱 3대, 단계마다 넣는 부하를 올린 ramp(11/28 다시 잰 값). 풀 10은 초당 약 8,400건에서 멈췄고, 풀 100은 10,808건까지 따라갔다(p95 128.9 ms).

| | 넣은 부하 | 풀 100 | 풀 10 |
|---|---|---|---|
| 2,000 | 2,000 | 2,000 | 2,000 |
| 2,800 | 2,800 | 2,800 | 2,800 |
| 3,600 | 3,600 | 3,600 | 3,599 |
| 4,400 | 4,400 | 4,400 | 4,400 |
| 5,200 | 5,200 | 5,199 | 5,200 |
| 6,000 | 6,000 | 5,999 | 5,999 |
| 6,800 | 6,800 | 6,798 | 6,772 |
| 7,600 | 7,600 | 7,351 | 7,282 |
| 8,400 | 8,400 | 8,400 | 8,240 |
| 9,200 | 9,200 | 9,200 | 8,516 |
| 10,000 | 10,000 | 10,002 | 8,362 |
| 10,800 | 10,800 | 10,808 | 8,344 |

출처: [docs/experiments/B2-커넥션-풀-크기.md](../../docs/experiments/B2-커넥션-풀-크기.md)

## 알림 278만 건 적재 속도: Kafka와 RabbitMQ

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="g5-brokers-dark.svg">
  <img src="g5-brokers.svg" alt="알림 278만 건 적재 속도: Kafka와 RabbitMQ" width="720">
</picture>

소비를 멈춰 쌓아 둔 알림 2,779,243건을 한꺼번에 처리할 때의 초당 적재 수. Kafka는 파티션이 6개라 소비자 12개가 6개보다 느렸다.

| | 소비자 3 | 소비자 6 | 소비자 12 |
|---|---|---|---|
| Kafka | 5,500 | 7,559 | 6,480 |
| RabbitMQ | 3,746 | 4,812 | 5,250 |

출처: [docs/experiments/G5-Kafka와-RabbitMQ.md](../../docs/experiments/G5-Kafka와-RabbitMQ.md)

## 느린 서버 한 대: 서버별 초당 요청

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="m4-servers-dark.svg">
  <img src="m4-servers.svg" alt="느린 서버 한 대: 서버별 초당 요청" width="720">
</picture>

app-3의 CPU를 0.3개로 묶고 초당 5,000건. 라운드 로빈은 느린 서버가 시간 초과로 빠졌다 들어오기를 되풀이해 오히려 덜 받았다. 전체 p99는 8,638.5 ms 대 102.8 ms.

| | app-1 | app-2 | app-3 (느림) |
|---|---|---|---|
| 라운드 로빈 | 2,023.8 | 2,021.2 | 170.7 |
| 연결 수 최소 | 2,287.8 | 2,342.5 | 324.3 |

출처: [docs/experiments/M4-느린-서버.md](../../docs/experiments/M4-느린-서버.md)

## 복제본이 응답하지 않을 때 실패율

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="m1-replica-drop-dark.svg">
  <img src="m1-replica-drop.svg" alt="복제본이 응답하지 않을 때 실패율" width="720">
</picture>

복제본 3306번으로 가는 패킷을 2분 동안 버렸다(부하 5분, 초당 약 5,000건). 기본 설정은 앱 스레드가 묶여 경로와 상관없이 거의 모든 요청이 실패했다.

| 항목 | 값 |
|---|---|
| 기본 설정 | 38.90% |
| 원본으로 넘기기 | 1.85% |
| 넘기기 + 소켓 대기 한도 | 1.89% |

출처: [docs/incidents/07-M1-네트워크-장애.md](../../docs/incidents/07-M1-네트워크-장애.md)

# 시간에 따른 변화

아래 그래프는 반납 전에 받아 둔 백업의 Prometheus를 다시 띄워(`infra/deploy/replay.sh`) 뽑은 시계열이다.
값은 `docs/graphs/data/`의 CSV에 그대로 있고, 파일 머리에 쓴 식(PromQL)과 주의할 점을 적었다. 그림의 표는 그 CSV다.

## 원본 DB 장애와 승격: 시간에 따른 요청

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="d7-timeline-dark.svg">
  <img src="d7-timeline.svg" alt="원본 DB 장애와 승격: 시간에 따른 요청" width="720">
</picture>

초당 3,000건(mixed) 중에 원본 MySQL을 SIGKILL했다. 초당 요청은 k6 누적 수의 15초 차이로 계산했다(k6가 지표를 보내는 간격이 장애 중에 벌어져 5초 차이는 들쭉날쭉하다). 원본을 죽이고 약 8초 뒤(16:22:53)부터 30초 동안 성공한 요청은 6건뿐이었다. 커넥션 대기의 빈칸은 앱이 지표 요청에도 답하지 못한 때다.

값(표): [d7.csv](data/d7.csv)  
기록: [docs/incidents/13-D7-원본-장애와-승격.md](../../docs/incidents/13-D7-원본-장애와-승격.md)

## 원본 디스크의 IOPS 버스트 소진 (주입하지 않은 장애)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="iops-burst-dark.svg">
  <img src="iops-burst.svg" alt="원본 디스크의 IOPS 버스트 소진 (주입하지 않은 장애)" width="720">
</picture>

A0 4차 ramp 중 db-1(50GB SSD, 기준 150 IOPS, 버스트 3,000 IOPS)의 디스크. 버스트 크레딧이 바닥나자 쓰기가 초당 약 4,100건에서 170건대로 떨어지고 지연이 1 ms 안팎에서 최대 296 ms가 됐다.

값(표): [iops.csv](data/iops.csv)  
기록: [docs/incidents/01-원본-디스크-IOPS-버스트-소진.md](../../docs/incidents/01-원본-디스크-IOPS-버스트-소진.md)

## 정시 공개 순간: 캐시 방식별 3분

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="a1-spike-dark.svg">
  <img src="a1-spike.svg" alt="정시 공개 순간: 캐시 방식별 3분" width="720">
</picture>

11/28 18:00(캐시 없음), 19:00(TTL), 21:00(사전 적재) 정각 재현. 정각에 회차 101개를 공개하고 부하를 초당 7,000건까지 올렸다. 캐시가 없으면 복제본 질의가 초당 22,039건까지 뛰었고(다른 두 방식은 최대 344건), 앱은 초당 약 5,000건에서 멈췄다.

값(표): [a1_none.csv](data/a1_none.csv), [a1_ttl.csv](data/a1_ttl.csv), [a1_prewarm.csv](data/a1_prewarm.csv)  
기록: [docs/problems/01-정시-공개-트래픽.md](../../docs/problems/01-정시-공개-트래픽.md)

## 8시간 연속 부하: 오르는 것이 없는지

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="e2-8h-dark.svg">
  <img src="e2-8h.svg" alt="8시간 연속 부하: 오르는 것이 없는지" width="720">
</picture>

초당 3,000건(mixed)을 8시간 동안. 부하가 초당 3,000건에 닿은 첫 분(22:13 KST)부터 그렸다. 힙은 GC로 오르내릴 뿐 바닥이 오르지 않았다.

값(표): [e2.csv](data/e2.csv)  
기록: [docs/experiments/E2-장시간.md](../../docs/experiments/E2-장시간.md)
