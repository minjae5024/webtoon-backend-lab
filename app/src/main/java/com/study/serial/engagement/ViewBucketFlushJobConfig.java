package com.study.serial.engagement;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 닫힌 조회수 버킷 하나를 DB에 반영하는 작업. 버킷 시작 시각(초)이 작업 식별 매개변수다.
 *
 * - 완료된 버킷은 JobRepository가 기억하므로 같은 매개변수로 다시 실행되지 않는다.
 * - 실패하면 같은 매개변수로 다시 실행할 때 마지막으로 확정된 청크 다음부터 이어 간다.
 * - 그래도 같은 (버킷, 회차)가 두 번 들어오면 episode_view_bucket의 기본 키가 막는다.
 */
@Configuration(proxyBeanMethods = false)
class ViewBucketFlushJobConfig {

	static final String JOB_NAME = "viewBucketFlush";

	static final int CHUNK_SIZE = 500;

	record BucketCount(long bucketStart, long episodeId, long count) {
	}

	@Bean
	Job viewBucketFlushJob(JobRepository jobRepository, Step viewBucketFlushStep) {
		return new JobBuilder(JOB_NAME, jobRepository).start(viewBucketFlushStep).build();
	}

	@Bean
	Step viewBucketFlushStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
			ItemStreamReader<BucketCount> viewBucketReader, ItemWriter<BucketCount> viewBucketWriter) {
		return new StepBuilder("viewBucketFlushStep", jobRepository).<BucketCount, BucketCount>chunk(CHUNK_SIZE)
			.transactionManager(transactionManager)
			.reader(viewBucketReader)
			.writer(viewBucketWriter)
			.build();
	}

	@Bean
	@StepScope
	ItemStreamReader<BucketCount> viewBucketReader(@Value("#{jobParameters['bucket']}") Long bucket,
			@Qualifier("counterRedis") StringRedisTemplate redis) {
		return new BucketReader(redis, bucket);
	}

	/**
	 * 처음 넣는 (버킷, 회차)일 때만 episode_stat에 더한다. 두 문장이 같은 청크 트랜잭션에 있어 함께 확정된다.
	 * INSERT IGNORE는 중복 키 외의 오류도 경고로 바꾸지만, 넣는 값이 모두 이 작업이 만든 숫자와 시각이라 그 경우가 없다.
	 */
	@Bean
	ItemWriter<BucketCount> viewBucketWriter(JdbcTemplate jdbc) {
		return chunk -> {
			for (BucketCount item : chunk) {
				int inserted = jdbc.update(
						"INSERT IGNORE INTO episode_view_bucket (bucket_start, episode_id, view_count) VALUES (?, ?, ?)",
						LocalDateTime.ofEpochSecond(item.bucketStart(), 0, ZoneOffset.UTC), item.episodeId(),
						item.count());
				if (inserted == 1) {
					jdbc.update("UPDATE episode_stat SET view_count = view_count + ? WHERE episode_id = ?",
							item.count(), item.episodeId());
				}
			}
		};
	}

	/**
	 * 버킷 해시 전체를 회차 번호 순으로 읽는다. 버킷은 이미 닫혀 더 늘지 않는다.
	 * 읽은 위치를 ExecutionContext에 남겨, 다시 실행하면 이어서 읽는다.
	 */
	static class BucketReader implements ItemStreamReader<BucketCount> {

		static final String POSITION = "position";

		private final StringRedisTemplate redis;

		private final long bucket;

		private List<BucketCount> items = List.of();

		private int position;

		BucketReader(StringRedisTemplate redis, long bucket) {
			this.redis = redis;
			this.bucket = bucket;
		}

		@Override
		public void open(ExecutionContext context) {
			Map<Object, Object> entries = this.redis.opsForHash().entries(CounterKeys.bucket(this.bucket));
			List<BucketCount> loaded = new ArrayList<>(entries.size());
			entries.forEach((episodeId, count) -> loaded.add(new BucketCount(this.bucket,
					Long.parseLong((String) episodeId), Long.parseLong((String) count))));
			loaded.sort(Comparator.comparingLong(BucketCount::episodeId));
			this.items = loaded;
			this.position = context.getInt(POSITION, 0);
		}

		@Override
		public BucketCount read() {
			return this.position < this.items.size() ? this.items.get(this.position++) : null;
		}

		@Override
		public void update(ExecutionContext context) {
			context.putInt(POSITION, this.position);
		}

	}

}
