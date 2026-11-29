# Spring Batch

## 왜 쓰는가

조회수 버킷 반영에서 필요한 것은 "이 버킷은 이미 반영했다"와 "중간에 멈췄으면 어디까지 했다"를 기록하는 일이다. 단순 스케줄러로도 반영 자체는 되지만, 이 기록과 재시작 처리를 직접 만들어야 한다. Spring Batch는 그 기록을 JobRepository가 DB에 남기고, 정해진 단위로 확정하며 이어 가는 구조를 준다.

좋아요 수 대조 보정은 회차 10만 건을 전부 훑는 일이라 한 트랜잭션으로 하면 락과 undo 로그가 커진다. 1,000건씩 끊어 확정하고, 멈추면 이어 가는 청크 처리가 그대로 맞는다.

## 내부 동작

**작업의 정체성: JobInstance**

작업 이름과 식별 매개변수의 조합이 JobInstance다. 실행 시도 하나하나는 JobExecution이다.

- 같은 JobInstance가 이미 COMPLETED이면 다시 실행하려 할 때 `JobInstanceAlreadyCompleteException`이 난다. 조회수 반영은 버킷 시작 시각을 식별 매개변수로 써서, 반영이 끝난 버킷이 다시 실행되는 것을 이것으로 막는다.
- 마지막 JobExecution이 FAILED이면 같은 매개변수로 실행할 때 새 JobExecution이 만들어지고 이전에 멈춘 곳부터 이어 간다.
- **프로세스가 SIGKILL이나 정전으로 죽으면 실행은 FAILED가 아니라 STARTED로 남는다.** 같은 매개변수로 다시 시작하면 실행기가 "아직 도는 중"으로 보고 `JobExecutionAlreadyRunningException`을 던진다. `JobOperator.recover()`(6.0에서 생겼다)나 `abandon()`으로 상태를 바꾼 뒤에야 다시 시작된다. 이 프로젝트의 조회수 반영(`ViewBucketFlusher`)에는 이 처리가 없어, 반영 중에 강제로 죽은 버킷은 다시 반영되지 않고 남는다(아래 "남은 한계").

**청크 처리**

```
트랜잭션 시작
  읽기 N번 (ItemReader)
  가공 (ItemProcessor, null을 돌려주면 그 항목은 쓰지 않는다)
  쓰기 한 번 (ItemWriter가 N개를 한꺼번에 받는다)
  스텝의 ExecutionContext 갱신 (읽은 위치 등)
트랜잭션 확정
```

쓰기와 "어디까지 읽었다"가 같은 트랜잭션에서 확정되므로, 확정된 청크는 다시 처리되지 않는다. 확정 전에 죽은 청크는 처음부터 다시 처리된다. 그래서 쓰기는 같은 항목을 두 번 받아도 결과가 같게(멱등하게) 만든다. 조회수 반영은 `INSERT IGNORE INTO episode_view_bucket`이 성공한 행만 더하는 것으로 이것을 지킨다.

**ItemStream**

리더가 `ItemStream`을 구현하면 `open`에서 이전 위치를 읽고, 청크가 확정될 때마다 `update`에서 위치를 남긴다. 조회수 버킷 리더는 해시를 회차 번호 순으로 정렬해 위치(몇 번째까지 읽었는지)를 저장한다.

**JdbcPagingItemReader**

`OFFSET`을 쓰지 않고 정렬 키의 마지막 값 다음부터 읽는다(`WHERE episode_id > ? ORDER BY episode_id LIMIT 1000`). 뒤쪽 페이지로 갈수록 느려지지 않고, 페이지 사이에 행이 추가돼도 건너뛰거나 겹치지 않는다.

**JobRepository**

`BATCH_JOB_INSTANCE`, `BATCH_JOB_EXECUTION`, `BATCH_STEP_EXECUTION`과 각 `_CONTEXT` 표에 실행 기록과 위치를 남긴다. 이 프로젝트는 스키마를 Flyway V2로 관리한다.

**6.0에서 달라진 것 (이 프로젝트가 쓴 부분)**

- 패키지가 바뀌었다. 예: `org.springframework.batch.core.job.Job`, `org.springframework.batch.infrastructure.item.ItemReader`.
- 청크 스텝은 `new StepBuilder(name, jobRepository).chunk(size).transactionManager(tm)`으로 만든다.
- 작업은 `JobOperator.start(job, parameters)`로 실행한다.

## 대안과 선택하지 않은 이유

| 대안 | 선택하지 않은 이유 |
|---|---|
| `@Scheduled` + 직접 만든 진행 기록 표 | 가능하지만 JobRepository가 하는 일을 다시 만드는 것이다 |
| Quartz | 일정 관리(클러스터 스케줄링, 오작동 처리)가 강점이다. 이 프로젝트의 문제는 일정이 아니라 처리 단위와 재시작이다 |
| DB 이벤트 스케줄러 / 저장 프로시저 | Redis에 있는 버킷을 읽을 수 없다 |

## 이 프로젝트에서 확인한 것

- 반영이 끝난 버킷이 Redis 정리 전에 다시 나타나도 `JobInstanceAlreadyCompleteException`으로 건너뛰고 정리만 한다. (`ViewCountTest`)
- 이미 반영된 (버킷, 회차)가 있으면 그 행만 건너뛰고 나머지를 더한다. (`ViewCountTest`)
- 대조 보정은 원본과 다른 행만 고친다. 테스트에서는 3건 중 2건을 고쳤다. (`LikeTest`)

## 본 가동에서 본 것

| 실험 | 본 것 | 어떤 동작인가 |
|---|---|---|
| A2 조회수 | 초당 8,000건에서 Redis 버킷 + 배치가 7,964건(p95 23.2 ms)을 처리하고 반영률 100.0%(열여섯 번). 매번 UPDATE는 3,462건에서 멈춤 | 조회는 Redis에 모으고, 배치가 닫힌 분 단위 버킷을 한꺼번에 더한다 |
| C2 배치 도중 worker 종료 | app-1을 배치가 도는 동안 죽여도 반영률 100.0%(조회 성공 102,073 = 늘어난 조회수). 빠짐·두 번 더함 0 | 마친 버킷은 JobInstance가 COMPLETED라 다시 돌지 않는다. 죽는 순간 반영 중이던 버킷이 있었는지는 확인하지 않았다. 있었다면 STARTED로 남아 다시 반영되지 않았을 것이다(위 "JobInstance") |
| M3 worker 2대 | 두 대가 함께 돌아도 반영률 100.0%(50,855 = 50,855) | 같은 버킷을 두 대가 시작해도 JobInstance(작업 이름 + 버킷)는 하나만 생긴다. 쓰기의 `INSERT IGNORE`가 한 번 더 막는다 |
| C3, D2 | 집계 Redis가 내려가거나 AOF 없이 다시 뜨면 배치가 반영하기 전의 조회수를 잃음 | 배치의 정확성은 "배치에 도착한 것"까지다. Redis에 쌓이는 동안의 손실은 Redis의 영속화가 정한다 |

## 남은 한계

- 반영 중에 worker가 강제로 죽은 버킷은 실행이 STARTED로 남는다. 다음 반영이 `JobExecutionAlreadyRunningException`으로 시작하지 못하고, `ViewBucketFlusher`가 이 예외를 잡아 넘어가므로 그 버킷은 Redis에 남은 채 반영되지 않는다. C2에서는 죽인 순간 반영 중인 작업이 있었는지 확인하지 않았고, 반영률이 100.0%라 이 경우에 걸리지 않은 것으로 본다. 고치려면 시작할 때 오래된 STARTED 실행을 `JobOperator.recover()`로 정리한다.
