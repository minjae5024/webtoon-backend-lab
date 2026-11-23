# Spring Batch

## 왜 쓰는가

조회수 버킷 반영에서 필요한 것은 "이 버킷은 이미 반영했다"와 "중간에 멈췄으면 어디까지 했다"를 기록하는 일이다. 단순 스케줄러로도 반영 자체는 되지만, 이 기록과 재시작 처리를 직접 만들어야 한다. Spring Batch는 그 기록을 JobRepository가 DB에 남기고, 정해진 단위로 확정하며 이어 가는 구조를 준다.

좋아요 수 대조 보정은 회차 10만 건을 전부 훑는 일이라 한 트랜잭션으로 하면 락과 undo 로그가 커진다. 1,000건씩 끊어 확정하고, 멈추면 이어 가는 청크 처리가 그대로 맞는다.

## 내부 동작

**작업의 정체성: JobInstance**

작업 이름과 식별 매개변수의 조합이 JobInstance다. 실행 시도 하나하나는 JobExecution이다.

- 같은 JobInstance가 이미 COMPLETED이면 다시 실행하려 할 때 `JobInstanceAlreadyCompleteException`이 난다. 조회수 반영은 버킷 시작 시각을 식별 매개변수로 써서, 반영이 끝난 버킷이 다시 실행되는 것을 이것으로 막는다.
- 마지막 JobExecution이 FAILED이면 같은 매개변수로 실행할 때 새 JobExecution이 만들어지고 이전에 멈춘 곳부터 이어 간다.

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
