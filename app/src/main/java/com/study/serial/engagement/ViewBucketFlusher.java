package com.study.serial.engagement;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 닫힌 버킷을 찾아 하나씩 반영 작업을 실행하고, 반영이 끝난 버킷을 Redis에서 지운다.
 * 버킷이 닫혔는지는 버킷을 만들 때와 같은 Redis 서버 시각으로 판단한다.
 *
 * 반영 중에 worker가 강제로 죽으면(SIGKILL, 정전) 그 실행은 FAILED가 아니라 STARTED로 남고, Spring Batch는 같은 버킷을
 * 다시 시작하지 않는다(JobExecutionAlreadyRunningException). 그 실행이 오래 갱신되지 않았으면 정리(JobOperator.recover)하고
 * 다시 시작한다. 다시 시작한 실행은 마지막으로 확정한 청크 다음부터 이어 가고, 쓰기는 (버킷, 회차)마다 한 번만 더해진다.
 */
@Component
public class ViewBucketFlusher {

	private static final Logger log = LoggerFactory.getLogger(ViewBucketFlusher.class);

	private final StringRedisTemplate redis;

	private final JobOperator jobOperator;

	private final JobRepository jobRepository;

	private final Job job;

	private final ViewSettings settings;

	private final MeterRegistry registry;

	ViewBucketFlusher(@Qualifier("counterRedis") StringRedisTemplate redis, JobOperator jobOperator,
			JobRepository jobRepository, @Qualifier("viewBucketFlushJob") Job job, ViewSettings settings,
			MeterRegistry registry) {
		this.redis = redis;
		this.jobOperator = jobOperator;
		this.jobRepository = jobRepository;
		this.job = job;
		this.settings = settings;
		this.registry = registry;
	}

	/** 반영한 버킷 수를 돌려준다. */
	public int flushClosedBuckets() {
		long now = this.redis.execute((RedisCallback<Long>) c -> c.serverCommands().time(TimeUnit.SECONDS));
		long closedBefore = now - (now % 60) - this.settings.getBucketGraceSeconds();
		Set<String> buckets = this.redis.opsForZSet()
			.rangeByScore(CounterKeys.BUCKET_INDEX, Double.NEGATIVE_INFINITY, closedBefore);
		int flushed = 0;
		for (String bucket : buckets == null ? Set.<String>of() : buckets) {
			if (flush(Long.parseLong(bucket))) {
				flushed++;
			}
		}
		return flushed;
	}

	boolean flush(long bucket) {
		try {
			JobExecution execution = start(new JobParametersBuilder().addLong("bucket", bucket).toJobParameters());
			if (execution.getStatus() != BatchStatus.COMPLETED) {
				log.warn("view bucket {} flush ended with {}. 다음 실행에서 이어 간다", bucket, execution.getStatus());
				this.registry.counter("views.flush", "result", "failed").increment();
				return false;
			}
		}
		catch (JobInstanceAlreadyCompleteException e) {
			// 반영은 끝났는데 Redis 정리 전에 멈췄던 버킷이다. 정리만 한다.
			this.registry.counter("views.flush", "result", "already_complete").increment();
		}
		catch (Exception e) {
			log.warn("view bucket {} flush could not start: {}", bucket, e.getMessage());
			this.registry.counter("views.flush", "result", "error").increment();
			return false;
		}
		this.redis.delete(CounterKeys.bucket(bucket));
		this.redis.opsForZSet().remove(CounterKeys.BUCKET_INDEX, String.valueOf(bucket));
		this.registry.counter("views.flush", "result", "completed").increment();
		return true;
	}

	private JobExecution start(JobParameters params) throws Exception {
		try {
			return this.jobOperator.start(this.job, params);
		}
		catch (JobExecutionAlreadyRunningException e) {
			if (!recoverIfStale(params)) {
				throw e;
			}
			return this.jobOperator.start(this.job, params);
		}
	}

	/** STARTED인 마지막 실행이 오래 갱신되지 않았으면 FAILED로 정리한다. 다른 worker가 지금 돌리는 실행은 건드리지 않는다. */
	private boolean recoverIfStale(JobParameters params) {
		JobExecution last = this.jobRepository.getLastJobExecution(this.job.getName(), params);
		if (last == null || !last.isRunning()) {
			return false;
		}
		// Spring Batch는 시각을 JVM 시간대의 LocalDateTime.now()로 남긴다. 같은 기준으로 잰다
		Duration idle = Duration.between(lastActivity(last), LocalDateTime.now());
		if (idle.compareTo(this.settings.getStaleFlushAfter()) < 0) {
			return false;
		}
		this.jobOperator.recover(last);
		log.warn("view flush execution {} was left STARTED for {}s. recovered and restarting", last.getId(),
				idle.toSeconds());
		this.registry.counter("views.flush.recovered").increment();
		return true;
	}

	private static LocalDateTime lastActivity(JobExecution execution) {
		Stream<LocalDateTime> job = Stream.of(execution.getLastUpdated(), execution.getStartTime(),
				execution.getCreateTime());
		Stream<LocalDateTime> steps = execution.getStepExecutions()
			.stream()
			.flatMap(step -> Stream.of(step.getLastUpdated(), step.getStartTime()));
		return Stream.concat(job, steps).filter(Objects::nonNull).max(LocalDateTime::compareTo).orElseThrow();
	}

}
