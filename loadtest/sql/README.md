# 실험용 SQL

`loadtest/sql.sh`로 load-1에서 실행한다. 파일마다 첫 줄에 실험 번호와 쓰는 법이 있다. 결과는 화면과 `loadtest/results/<시각>-sql-<파일>.txt`에 남는다.

```bash
loadtest/sql.sh <db-1 | db-2> [--root] <파일> [이름=값 ...]
```

| 파일 | 실험 | 대상 | 하는 일 |
|---|---|---|---|
| `f1-explain.sql` | F1 | db-1 | 앱의 주요 질의 7개와 깊은 쪽(OFFSET과 커서)을 `EXPLAIN ANALYZE`로 실제 실행한다 |
| `f1-index.sql mode=INVISIBLE\|VISIBLE` | F1 | db-1 | 조회용 인덱스 세 개를 옵티마이저에서 숨기거나 되살린다 |
| `h2-replica-workers.sql workers=N` | H2 | db-2, `--root` | 복제본의 적용 스레드 수를 바꾼다 |
| `h4-ddl.sql kind=instant\|inplace\|copy\|cleanup [lwt=초]` | H4 | db-1 | 부하 중 `wallet` 구조 변경. 방식마다 걸린 시간을 본다 |
| `h4-mdl-holder.sql seconds=N` | H4 | db-1 | 끝나지 않은 트랜잭션으로 메타데이터 락을 쥐고 있는다 |
| `h4-locks.sql` | H4 | db-1, `--root` | 메타데이터 락을 기다리는 세션 |
| `h5-buffer-pool.sql [bytes=N]` | H5 | db-1·db-2, `--root` | 버퍼 풀 크기를 실행 중에 바꾸고 적중률 재료를 본다 |
| `h1-semisync.sql side=source\|replica mode=on\|off` | H1 | db-1·db-2, `--root` | 반동기 복제를 켜고 끈다. 복제본 먼저 켠다 |
| `replica-caught-up.sql` | 실행기 | db-2, `--root` | 복제본이 받은 변경을 다 적용하지 않았으면 오류로 끝난다. 실행기가 묶음마다 시작 전에 기다린다 |
| `replica-durability.sql mode=relaxed\|durable` | 복제 지연 | db-2, `--root` | 복제본의 커밋마다 fsync를 끄고 켠다(`SET PERSIST`). 승격(D7) 전에는 durable로 |
| `wallet-refill.sql [batch=N]` | A3, 구매가 섞인 부하 | db-1, `--root` | 지갑 잔액을 처음 충전액으로 되돌린다. 차이만큼 CHARGE 원장을 남겨 잔액 = 원장 합계를 지킨다. 실행기가 쉴 때 한다 |
| `a1-cleanup.sql` | A1 | db-1 | 정각 재현 회차의 공개를 되돌린다(2099년 공개 예정). 오늘 공개, 작품 목록, 대상 ID에서 빠진다 |
| `publish-now.sql count=N` | D3, G2, G5 | db-1 | 구독자가 많은 작품 N개에 지금 공개되는 회차를 넣어, 정각을 기다리지 않고 알림 발송을 일으킨다 |
| `d3-notifications.sql at=...` | D3, G5, M3 | db-1 | 한 번의 공개로 적재된 알림 수와 구독자 수. `at=latest`는 마지막 `publish-now` |
| `notifications-done.sql at=...` | D3, G5, M3 | db-1 | 기대한 알림이 모두 적재되지 않았으면 오류로 끝난다. 실행기의 `poll`이 쓴다 |

- 값이 숫자면 숫자로, 아니면 문자열로 `SET @이름`에 들어간다.
- 한두 줄은 `loadtest/sql.sh db-1 - <<< "SELECT ..."`로 바로 실행한다.
- 복제 지연을 밀리초 단위로 재는 것은 SQL 파일이 아니라 `loadtest/repl-lag.sh <초>`다.
