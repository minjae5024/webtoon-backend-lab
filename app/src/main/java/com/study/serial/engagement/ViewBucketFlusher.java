package com.study.serial.engagement;

import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 닫힌 버킷을 찾아 하나씩 반영 작업을 실행하고, 반영이 끝난 버킷을 Redis에서 지운다.
 * 버킷이 닫혔는지는 버킷을 만들 때와 같은 Redis 서버 시각으로 판단한다.
 */
@Component
public class ViewBucketFlusher {

	private static final Logger log = LoggerFactory.getLogger(ViewBucketFlusher.class);

	private final StringRedisTemplate redis;

	private final JobOperator jobOperator;

	private final Job job;

	private final ViewSettings settings;

	private final MeterRegistry registry;

	ViewBucketFlusher(@Qualifier("counterRedis") StringRedisTemplate redis, JobOperator jobOperator,
			@Qualifier("viewBucketFlushJob") Job job, ViewSettings settings, MeterRegistry registry) {
		this.redis = redis;
		this.jobOperator = jobOperator;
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
			JobExecution execution = this.jobOperator.start(this.job,
					new JobParametersBuilder().addLong("bucket", bucket).toJobParameters());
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

}
