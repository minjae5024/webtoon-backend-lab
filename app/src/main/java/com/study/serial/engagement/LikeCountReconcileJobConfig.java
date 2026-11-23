package com.study.serial.engagement;

import java.util.Map;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 좋아요 수(episode_stat.like_count)를 원본(episode_like 행 수)과 대조해 다른 것만 고친다.
 *
 * 회차 10만 건을 episode_id 순으로 1,000건씩 읽는다(키셋 페이징). 청크마다 확정하고 읽은 위치를 남기므로,
 * 중간에 멈춰도 같은 매개변수로 다시 실행하면 멈춘 페이지부터 이어 간다.
 */
@Configuration(proxyBeanMethods = false)
class LikeCountReconcileJobConfig {

	static final String JOB_NAME = "likeCountReconcile";

	static final int CHUNK_SIZE = 1000;

	record LikeCount(long episodeId, long recorded, long actual) {
	}

	@Bean
	Job likeCountReconcileJob(JobRepository jobRepository, Step likeCountReconcileStep) {
		return new JobBuilder(JOB_NAME, jobRepository).start(likeCountReconcileStep).build();
	}

	@Bean
	Step likeCountReconcileStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
			JdbcPagingItemReader<LikeCount> likeCountReader, ItemWriter<LikeCount> likeCountWriter) {
		ItemProcessor<LikeCount, LikeCount> mismatchOnly = item -> item.recorded() == item.actual() ? null : item;
		return new StepBuilder("likeCountReconcileStep", jobRepository).<LikeCount, LikeCount>chunk(CHUNK_SIZE)
			.transactionManager(transactionManager)
			.reader(likeCountReader)
			.processor(mismatchOnly)
			.writer(likeCountWriter)
			.build();
	}

	@Bean
	@StepScope
	JdbcPagingItemReader<LikeCount> likeCountReader(DataSource dataSource) throws Exception {
		return new JdbcPagingItemReaderBuilder<LikeCount>().name("likeCountReader")
			.dataSource(dataSource)
			.selectClause("""
					SELECT st.episode_id, st.like_count,
					       (SELECT COUNT(*) FROM episode_like l WHERE l.episode_id = st.episode_id) AS actual
					""")
			.fromClause("FROM episode_stat st")
			.sortKeys(Map.of("episode_id", Order.ASCENDING))
			.rowMapper((rs, i) -> new LikeCount(rs.getLong("episode_id"), rs.getLong("like_count"),
					rs.getLong("actual")))
			.pageSize(CHUNK_SIZE)
			.build();
	}

	@Bean
	ItemWriter<LikeCount> likeCountWriter(JdbcTemplate jdbc) {
		return chunk -> {
			for (LikeCount item : chunk) {
				jdbc.update("UPDATE episode_stat SET like_count = ? WHERE episode_id = ?", item.actual(),
						item.episodeId());
			}
		};
	}

}
