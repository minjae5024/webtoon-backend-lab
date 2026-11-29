# nginx (입구: 분배, 장애 판단, 요청 제한)

## 왜 쓰는가

앱 서버 세 대 앞에 입구 하나가 있어야 한다. 입구가 하는 일은 네 가지다. 외부에는 읽기 전용 GET만 열고(경로 제한), 요청을 앱 세 대에 나누고(분배), 응답하지 않는 앱을 잠시 빼고(장애 판단), 넘치는 요청을 거절한다(요청 제한). 관리형 Load Balancer를 두어도 경로 제한 때문에 그 뒤에 nginx가 다시 필요해, edge-1의 nginx가 분배까지 맡는다(ADR 0014). 설정을 실험마다 바꿔 가며 잴 수 있다는 것도 이유다.

본 가동에서는 원인이 nginx의 동작에 있던 일이 여럿이다(A0의 한계, D7과 M1의 읽기 실패, E1 drain의 실패). 앱 지표만 보면 원인이 보이지 않는다.

## 내부 동작

**프로세스와 연결 상한**

master 프로세스 하나와 worker 여러 개(`worker_processes auto`, CPU 수만큼)다. worker 하나가 이벤트 루프(epoll)로 수천 개의 연결을 함께 다룬다. `worker_connections`는 worker 하나가 동시에 여는 연결의 상한인데, **클라이언트 쪽 연결과 앱 쪽 연결을 함께 센다.** 프록시하는 요청 하나가 연결 두 개를 쓴다. 연결마다 파일 디스크립터 하나를 쓰므로 `worker_rlimit_nofile`도 함께 올려야 한다.

A0에서 초당 7,000건부터 실패가 이어진 원인이 이것이었다. 이미지 기본값(1,024)이라 오류 로그에 `worker_connections are not enough`와 `accept4() failed (24: No file descriptors available)`가 남았다. 16,384로 올리자 한계가 초당 10,000건으로 올라갔다(#57).

**분배 (`upstream`)**

- 기본은 가중치 라운드 로빈이다. 빠진 서버는 건너뛰지만, 서버가 얼마나 바쁜지는 보지 않고 차례대로 보낸다.
- `least_conn`은 지금 처리 중인 연결이 가장 적은 서버에 보낸다(같으면 라운드 로빈). 느린 서버에는 연결이 쌓이므로 저절로 덜 보낸다.
- 이 프로젝트의 `upstream`에는 `zone`이 없다. 그래서 worker마다 연결 수와 실패 수를 따로 센다. least_conn도 worker 안에서만 고르게 나누고, 서버를 빼는 판단도 worker마다 따로 한다. 모든 worker가 한 서버를 빼려면 worker 수만큼의 실패가 필요하다.

**수동 장애 판단 (`max_fails`, `fail_timeout`)**

nginx(오픈 소스)는 앱에 따로 헬스 체크를 보내지 않는다. 실제 요청의 결과로 판단한다. `fail_timeout` 동안 실패가 `max_fails`번이면 그 서버를 `fail_timeout` 동안 뺀다(이 프로젝트는 3번, 5초). 무엇이 실패인지는 `proxy_next_upstream`이 정한다. 기본값 `error timeout`이라 연결 오류와 시간 초과(`proxy_read_timeout`, 이 프로젝트는 10초)가 실패다. 앱의 500 응답은 실패로 세지 않는다.

모든 서버가 빠지면 nginx는 앱에 보내지도 않고 바로 502를 돌려준다(오류 로그에는 `no live upstreams`). 그래서 **앱이 느려서 시간 초과가 쌓이면, 살아 있는 경로까지 몇 ms 만에 502가 된다.** M1에서 이 줄이 536,755번 찍혔다.

**다시 보내기 (`proxy_next_upstream`)**

한 서버에서 실패하면 다음 서버로 다시 보낸다. 단, 1.9.13부터 **요청을 이미 앱에 보낸 뒤라면 멱등하지 않은 메서드(POST, PATCH, LOCK)는 다시 보내지 않는다**(`non_idempotent`를 붙여야 보낸다). 같은 구매가 두 서버에서 처리되는 것을 막기 위해서다. 그래서 앱 장애(D6, E1)에서 실패는 늘 POST였고 GET은 0이었다.

**앱 쪽 keepalive (`keepalive 64`)**

`upstream`에 `keepalive N`을 두면 worker마다 앱으로 가는 연결을 N개까지 놀려 두고 다시 쓴다. 이 프로젝트의 nginx 1.27에서는 HTTP/1.1과 `Connection ""`을 함께 줘야 한다(`proxy_http_version 1.1`, `proxy_set_header Connection ""`). 연결을 새로 맺는 비용은 줄지만, **앱이 그 연결을 닫는 순간 nginx가 같은 연결로 요청을 보내면 그 요청은 실패한다.** 앱을 내릴 때(E1 immediate, graceful) 생긴 POST 502가 이것으로 본다.

**설정 다시 읽기 (`nginx -s reload`)**

master가 새 설정을 확인한 뒤 새 worker를 띄우고, 옛 worker에게 우아한 종료를 알린다. 옛 worker는 새 연결을 받지 않고 처리 중인 요청은 끝내지만, **쉬고 있던 클라이언트 keepalive 연결은 닫는다**(nginx 소스의 동작이다. nginx.org 문서에는 적혀 있지 않다). 클라이언트가 막 그 연결로 요청을 보냈다면 nginx가 읽기 전에 끊기므로 접근 로그에도 남지 않는다. E1의 drain(서버를 빼고 넣을 때마다 reload)에서 nginx 로그에 없는 실패 10건이 이것으로 본다.

**요청 제한 (`limit_req`)**

새는 양동이(leaky bucket) 방식이다. `rate`만큼 흘려보내고, 넘친 요청은 `burst`까지 줄을 세운다. `nodelay`면 줄에 선 요청도 기다리지 않고 바로 처리하되 줄의 자리는 rate대로 비운다. 줄까지 차면 바로 거절한다(기본 503, 이 프로젝트는 `limit_req_status 429`). 키(`limit_req_zone $server_port`)마다 따로 센다. 부하 발생기가 한 대라 주소로 나누면 한 사람만 막는 꼴이 되어, 늘 같은 값인 `$server_port`로 입구 전체를 하나로 셌다.

**입구 캐시 (H6, `proxy_cache`)**

공개 경로의 200 응답을 1초 동안 nginx가 가진다. `proxy_cache_lock on`이면 같은 키가 비었을 때 한 요청만 앱에 보내고 나머지는 기다린다(캐시 쪽 분산 락과 같은 일). `proxy_cache_use_stale updating`이면 새 값을 받는 동안 옛 값을 준다.

## 대안과 선택하지 않은 이유

| 대안 | 선택하지 않은 이유 |
|---|---|
| NCP Load Balancer | 크레딧 적용 대상이지만 경로 제한 때문에 뒤에 nginx를 다시 둬야 한다(ADR 0014). 분배 방식, 장애 판단, 요청 제한을 실험마다 바꾸고 로그를 직접 보기도 어렵다 |
| HAProxy | 능동 헬스 체크, 런타임 API로 서버 빼기(reload 없이)가 기본이다. E1의 drain 실패는 HAProxy라면 생기지 않았을 수 있다. 경로 제한과 캐시까지 한 곳에서 하려고 nginx를 골랐다 |
| Envoy | 재시도 정책, 이상치 감지(outlier detection), 동적 설정이 강하다. 서버 세 대 규모에는 설정이 무겁다 |
| nginx Plus | 능동 헬스 체크와 API로 upstream 바꾸기가 있지만 유료다 |

## 본 가동에서 본 것

| 실험 | 본 것 | nginx의 어떤 동작인가 |
|---|---|---|
| A0 한계 | 초당 7,000건부터 실패. 연결 상한 1,024 → 16,384로 올리자 한계 10,000건 | `worker_connections`는 클라이언트와 앱 연결을 함께 센다 |
| D6 앱 SIGKILL | 실패 9건, 모두 POST, nginx 502 9줄과 같음 | 실패한 GET은 다른 서버로 다시 보내고 POST는 보내지 않는다 |
| E1 순차 배포 | immediate 502 16건, graceful 502 10건(모두 POST), drain은 nginx 로그에 없는 연결 오류 10건 | 앱 쪽 keepalive 연결이 닫히는 순간, reload로 클라이언트 keepalive가 닫히는 순간(추정) |
| M4 느린 서버 | 라운드 로빈 p99 8.6초, 느린 서버가 오히려 덜 받음(초당 171 대 324건). least_conn p99 103 ms | 라운드 로빈은 같은 몫을 보내 시간 초과로 빠졌다 들어오기를 되풀이, least_conn은 연결 수로 몫을 줄임 |
| B4 요청 제한 | 거절 470,642건이 모두 429, 성공 처리량 1.9배. 구매도 9,390건 거절 | 새는 양동이. 키 하나라 경로를 가리지 않는다 |
| M1 복제본 무응답 | 주입 동안 경로와 상관없이 거의 모든 요청이 실패(p95 21.3 ms). nginx 로그에 `no live upstreams` 536,755줄, 502도 536,755건 | 시간 초과가 쌓여 세 대가 모두 빠짐 |
| D7 원본 종료 | 복제본만 쓰는 경로까지 같은 비율로 실패, 실패한 GET의 p95 3 ~ 6 ms | M1과 같은 모양(그 시간의 nginx 로그가 백업에 없어 추정) |
| H6 입구 1초 캐시 | p95 13.4 ms, 입구가 요청의 약 79%를 받음 | `proxy_cache_lock`, `use_stale` |

## 남은 한계

- D7에서 nginx가 앱을 모두 뺀 것은 응답 시간과 경로 분포로 판단했다. 그 시간의 nginx 로그가 백업에 없다. 같은 모양의 M1에서는 `no live upstreams` 536,755줄로 확인했다.
- E1의 두 원인(앱 쪽, 클라이언트 쪽 keepalive)은 수와 코드로 맞춘 추정이다. 패킷은 보지 않았다.
- 능동 헬스 체크와 동적 upstream은 재지 않았다.
