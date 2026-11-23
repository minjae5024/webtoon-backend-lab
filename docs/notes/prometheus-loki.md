# Prometheus와 Loki (지표와 로그)

## 왜 쓰는가

핵심 문제 3개는 "개선 전후를 수치로 비교한다"가 목표다. 부하 발생기(k6)가 보는 응답 시간만으로는 왜 느린지 알 수 없다. 같은 시간축에서 앱의 커넥션 풀 대기, MySQL 행 락 대기, Redis 명령 수, 서버 CPU를 함께 봐야 병목이 어디인지 말할 수 있다. 장애 주입 회고에서는 "그 시각에 무슨 오류가 났는지"를 로그로 찾아야 한다.

## 내부 동작

**Prometheus: 끌어오는(pull) 수집**

- 설정된 대상의 `/metrics`(앱은 `/actuator/prometheus`)를 정해진 간격(여기서는 5초)마다 HTTP로 가져온다. 대상이 응답하지 않으면 `up` 지표가 0이 된다. 그래서 "지표가 없다"와 "대상이 죽었다"를 구분할 수 있다.
- 시계열은 지표 이름과 꼬리표(label) 조합 하나다. 꼬리표 값이 늘어날 때마다 시계열이 늘어난다(카디널리티). 그래서 회원 번호나 회차 번호를 꼬리표로 넣지 않는다. 앱의 `uri` 꼬리표는 `/episodes/{episodeId}`처럼 경로 틀로 남는다.
- 저장은 로컬 TSDB다. 최근 2시간은 메모리(head block)와 WAL에 두고, 이후 2시간 단위 블록으로 디스크에 내린다.
- 카운터는 계속 늘어나는 값이라 그대로 보지 않는다. `rate(x[1m])`로 초당 증가량을 본다. 앱이 다시 뜨면 카운터가 0으로 돌아가는데, `rate`는 감소를 재시작으로 보고 보정한다.
- 응답 시간 분포는 히스토그램(`_bucket{le=...}`)으로 받는다. `histogram_quantile(0.99, sum by (le, uri) (rate(..._bucket[1m])))`는 구간별 개수로 p99를 추정한다. 인스턴스별 백분위수를 평균하면 틀리므로, 구간 개수를 먼저 더한 뒤 계산한다. 이 때문에 앱에서 `percentiles-histogram`을 켰다.

**k6는 밀어 넣는다(remote write)**

k6는 짧게 떴다가 끝나는 프로세스라 끌어오기 대상으로 두기 어렵다. Prometheus의 remote write 수신을 켜고(`--web.enable-remote-write-receiver`), k6가 측정값을 `/api/v1/write`로 보낸다. 그래서 `edge-1`의 9090을 VPC 안에 열었다.

**Loki: 꼬리표만 색인하는 로그 저장소**

- Elasticsearch처럼 본문 전체를 색인하지 않는다. 꼬리표(`host`, `role`, `service`)로 로그 묶음(stream)을 찾고, 그 안의 본문은 시간순 청크를 압축해 두었다가 질의할 때 훑는다(`|= "ERROR"`).
- 색인이 작아 한 대로 충분하고 저장 비용이 낮다. 대신 꼬리표 없이 본문 전체에서 찾는 질의는 느리다. 그래서 꼬리표를 서버·역할·서비스로 좁게 둔다. 요청 식별자를 꼬리표로 넣지 않는다(요청마다 stream이 생긴다).
- Alloy가 Docker 소켓으로 컨테이너 목록과 로그를 읽어 보낸다. 앱이 파일에 쓰거나 로그 전송 라이브러리를 넣을 필요가 없다.

**요청 식별자로 로그 묶기**

nginx가 `X-Request-Id`를 만들어 앱에 넘기고 접근 로그에 `rid=`로 남긴다. 앱은 필터에서 같은 값을 MDC에 넣어 로그 줄마다 붙이고 응답 헤더로 돌려준다. 처리하지 못한 예외는 Tomcat이 아니라 예외 처리기에서 로그를 남긴다. Tomcat이 남기는 시점에는 필터를 빠져나와 MDC가 비어 있기 때문이다.

## 대안과 선택하지 않은 이유

| 대안 | 선택하지 않은 이유 |
|---|---|
| 밀어 넣기 방식(StatsD, OpenTelemetry Collector로 push) | 대상이 살아 있는지를 따로 확인해야 한다. 서버와 대상이 고정된 이 구성에서는 끌어오기가 단순하다 |
| ELK(Elasticsearch, Logstash, Kibana) | 본문 전체 색인이라 메모리와 디스크를 많이 쓴다. 로그량이 많지 않고 꼬리표로 좁혀 찾는 것으로 충분하다 |
| NCP Cloud Insight, Cloud Log Analytics | 크레딧 적용 여부를 확인하지 못했다. 반납 후 홈서버로 옮길 때 같은 구성을 쓸 수 없다 |
| 분산 추적(Micrometer Tracing, Zipkin) | 서비스가 하나라 호출 사이를 이을 일이 적다. 요청 식별자로 nginx와 앱 로그를 잇는 것으로 시작한다 |
| 수집 간격 15초(기본) | 부하 테스트 한 번이 몇 분이라 정시 공개 직후의 급증이 한두 점으로만 보인다. 5초로 줄였다 |

## 이 프로젝트에서 확인한 것 (2026-11-23, 로컬 예행)

- `infra/deploy/rehearsal/check-monitoring.py`로 수집 대상 9개(app, mysql 원본·복제본, redis 캐시·집계, kafka, postgres, node, prometheus)가 전부 up인 것을 확인했다.
- 대시보드의 질의 49개가 오류 없이 실행됐다. 처음에는 두 질의가 틀렸고 예행에서 찾았다.
  - MySQL 8.4에서 `SHOW REPLICA STATUS`의 열 이름이 바뀌어 복제 지연 지표 이름이 `mysql_slave_status_seconds_behind_source`였다(`..._master`가 아니다).
  - kafka-exporter는 확정한 오프셋이 없는 파티션의 지연을 -1로 내보내 합계가 음수가 됐다. 0으로 잘라 더한다.

- 요청 식별자로 nginx와 앱 로그를 묶을 수 있는지 확인했다. 검색용 PostgreSQL을 멈추고 `X-Request-Id: trace-rehearsal-003`으로 요청하자, Loki에서 그 값으로 nginx 접근 로그(`rid=`), HikariCP 경고, 예외 처리기의 오류 로그가 함께 나왔다. 응답은 500 문제 응답(`INTERNAL_ERROR`)이었다.

## 남은 한계

- Prometheus와 Loki가 한 대라 `edge-1`이 죽으면 그동안의 지표와 로그를 잃는다. 측정과 장애 주입 기간에만 쓰므로 받아들인다.
- 경보(Alertmanager)는 두지 않았다. 사람이 대시보드를 보며 측정한다.
