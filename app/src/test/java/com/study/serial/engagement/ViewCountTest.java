package com.study.serial.engagement;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 조회수 반영 방식별 동작. 기본 데이터에서 1화(id 1)는 무료로 공개되어 있다.
 * Redis 버킷은 Redis 서버 시각으로 정해져 테스트 시계로 옮길 수 없다. 그래서 "닫힌 버킷"은 과거 시각의 키를 직접 만들어 흉내 낸다.
 */
class ViewCountTest extends IntegrationTest {

	/** 2020-01-01 00:00 UTC. 반드시 닫혀 있는 버킷 */
	static final long OLD_BUCKET = 1_577_836_800L;

	@Autowired
	ViewBucketFlusher flusher;

	@Autowired
	MemoryViewFlusher memoryFlusher;

	@Autowired
	@Qualifier("counterRedis")
	StringRedisTemplate counter;

	@Autowired
	JobRepository jobRepository;

	@Autowired
	@Qualifier("viewBucketFlushJob")
	Job flushJob;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("DIRECT: 조회마다 DB에 바로 더한다")
	void directUpdatesDatabase() {
		this.viewSettings.setMode(ViewCountMode.DIRECT);

		view(1, 3);

		assertThat(viewCount(1)).isEqualTo(3);
	}

	@Test
	@DisplayName("REDIS: 조회는 지금 분의 버킷에만 쌓이고 DB는 그대로다")
	void redisAccumulatesInCurrentBucket() {
		view(1, 3);

		assertThat(viewCount(1)).isZero();
		String bucket = this.counter.opsForZSet().range(CounterKeys.BUCKET_INDEX, 0, -1).iterator().next();
		assertThat(this.counter.opsForHash().get(CounterKeys.bucket(Long.parseLong(bucket)), "1")).isEqualTo("3");
	}

	@Test
	@DisplayName("REDIS: 지금 분의 버킷은 닫히지 않았으므로 반영하지 않는다")
	void openBucketIsNotFlushed() {
		view(1, 3);

		assertThat(this.flusher.flushClosedBuckets()).isZero();
		assertThat(viewCount(1)).isZero();
	}

	@Test
	@DisplayName("REDIS: 닫힌 버킷을 반영하면 DB에 더하고 Redis에서 지운다")
	void flushesClosedBucket() {
		bucket(OLD_BUCKET, Map.of("1", "3", "2", "5"));

		assertThat(this.flusher.flushClosedBuckets()).isEqualTo(1);

		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(viewCount(2)).isEqualTo(5);
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isFalse();
		assertThat(this.counter.opsForZSet().size(CounterKeys.BUCKET_INDEX)).isZero();
	}

	@Test
	@DisplayName("REDIS: 반영을 마친 뒤 Redis 정리 전에 멈춰 같은 버킷이 다시 나와도 두 번 더하지 않는다")
	void completedBucketIsNotAppliedTwice() {
		bucket(OLD_BUCKET, Map.of("1", "3"));
		this.flusher.flushClosedBuckets();

		bucket(OLD_BUCKET, Map.of("1", "3"));

		assertThat(this.flusher.flushClosedBuckets()).isEqualTo(1);
		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isFalse();
	}

	@Test
	@DisplayName("REDIS: 이미 반영된 (버킷, 회차)는 건너뛰고 나머지만 더한다")
	void skipsRowsAlreadyApplied() {
		this.jdbc.sql("INSERT INTO episode_view_bucket (bucket_start, episode_id, view_count) VALUES (?, 1, 3)")
			.param(LocalDateTime.ofEpochSecond(OLD_BUCKET, 0, ZoneOffset.UTC))
			.update();
		bucket(OLD_BUCKET, Map.of("1", "3", "2", "5"));

		this.flusher.flushClosedBuckets();

		assertThat(viewCount(1)).isZero();
		assertThat(viewCount(2)).isEqualTo(5);
	}

	@Test
	@DisplayName("REDIS: 반영 중에 강제로 죽은 실행(STARTED)이 오래됐으면 정리하고 그 버킷을 반영한다")
	void recoversStaleExecutionLeftByKilledWorker() {
		JobExecution stale = startedExecution(OLD_BUCKET);
		age(stale, Duration.ofHours(1));
		bucket(OLD_BUCKET, Map.of("1", "3", "2", "5"));

		assertThat(this.flusher.flushClosedBuckets()).isEqualTo(1);

		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(viewCount(2)).isEqualTo(5);
		assertThat(status(stale)).isEqualTo("FAILED");
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isFalse();
	}

	@Test
	@DisplayName("REDIS: 방금까지 갱신된 실행은 다른 worker가 돌리는 중으로 보고 건드리지 않는다")
	void leavesRecentlyActiveExecutionAlone() {
		JobExecution running = startedExecution(OLD_BUCKET);
		bucket(OLD_BUCKET, Map.of("1", "3"));

		assertThat(this.flusher.flushClosedBuckets()).isZero();

		assertThat(viewCount(1)).isZero();
		assertThat(status(running)).isEqualTo("STARTED");
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isTrue();
	}

	@Test
	@DisplayName("MEMORY: 인스턴스에 모았다가 반영할 때 한 번에 더한다")
	void memoryFlushesInBatch() {
		this.viewSettings.setMode(ViewCountMode.MEMORY);
		view(1, 3);
		assertThat(viewCount(1)).isZero();

		assertThat(this.memoryFlusher.flush()).isEqualTo(1);

		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(this.memoryFlusher.flush()).isZero();
	}

	@Test
	@DisplayName("구매하지 않은 유료 회차는 세지 않는다")
	void lockedEpisodeIsNotCounted() {
		this.viewSettings.setMode(ViewCountMode.DIRECT);

		this.mvc.get().uri("/episodes/2").header("X-Member-Id", "7").exchange();

		assertThat(viewCount(2)).isZero();
	}

	@Test
	@DisplayName("실시간 순위는 이번 시간대의 조회수 순서다")
	void ranksByViewsInCurrentHour() {
		this.fixtures.purchase(7, 2, 300);
		view(1, 2);
		view(2, 5);

		assertThat(this.mvc.get().uri("/rankings/realtime?size=2")).hasStatusOk()
			.bodyJson()
			.isLenientlyEqualTo("""
					[{"rank": 1, "episodeId": 2, "seriesTitle": "작품 1", "views": 5},
					 {"rank": 2, "episodeId": 1, "views": 2}]
					""");
	}

	private void view(long episodeId, int times) {
		for (int i = 0; i < times; i++) {
			this.mvc.get().uri("/episodes/{id}", episodeId).header("X-Member-Id", "7").exchange();
		}
	}

	private void bucket(long bucketStart, Map<String, String> counts) {
		this.counter.opsForHash().putAll(CounterKeys.bucket(bucketStart), counts);
		this.counter.opsForZSet().add(CounterKeys.BUCKET_INDEX, String.valueOf(bucketStart), bucketStart);
	}

	/** 반영 작업을 시작한 채 프로세스가 죽은 것처럼, 작업과 단계가 STARTED인 실행을 만든다. */
	private JobExecution startedExecution(long bucketStart) {
		JobParameters params = new JobParametersBuilder().addLong("bucket", bucketStart).toJobParameters();
		JobInstance instance = this.jobRepository.createJobInstance(this.flushJob.getName(), params);
		JobExecution execution = this.jobRepository.createJobExecution(instance, params, new ExecutionContext());
		execution.setStatus(BatchStatus.STARTED);
		execution.setStartTime(LocalDateTime.now());
		this.jobRepository.update(execution);
		StepExecution step = this.jobRepository.createStepExecution("viewBucketFlushStep", execution);
		step.setStatus(BatchStatus.STARTED);
		step.setStartTime(LocalDateTime.now());
		this.jobRepository.update(step);
		return execution;
	}

	/**
	 * 그만큼 오래된 것처럼 실행 시각을 고친다. Spring Batch는 JVM 시간대의 LocalDateTime을 Timestamp로 바꿔 쓴다.
	 * LocalDateTime을 그대로 넘기면 드라이버가 시간대를 바꾸지 않아 읽을 때 어긋나므로, 같은 방식(Timestamp)으로 쓴다.
	 */
	private void age(JobExecution execution, Duration by) {
		Timestamp past = Timestamp.valueOf(LocalDateTime.now().minus(by));
		this.jdbc.sql("UPDATE BATCH_JOB_EXECUTION SET CREATE_TIME = ?, START_TIME = ?, LAST_UPDATED = ? WHERE JOB_EXECUTION_ID = ?")
			.params(past, past, past, execution.getId())
			.update();
		this.jdbc.sql("UPDATE BATCH_STEP_EXECUTION SET CREATE_TIME = ?, START_TIME = ?, LAST_UPDATED = ? WHERE JOB_EXECUTION_ID = ?")
			.params(past, past, past, execution.getId())
			.update();
	}

	private String status(JobExecution execution) {
		return this.jdbc.sql("SELECT STATUS FROM BATCH_JOB_EXECUTION WHERE JOB_EXECUTION_ID = ?")
			.param(execution.getId())
			.query(String.class)
			.single();
	}

	private long viewCount(long episodeId) {
		return this.jdbc.sql("SELECT view_count FROM episode_stat WHERE episode_id = ?")
			.param(episodeId)
			.query(Long.class)
			.single();
	}

}
