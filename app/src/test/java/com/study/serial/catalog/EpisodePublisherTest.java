package com.study.serial.catalog;

import java.time.Instant;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class EpisodePublisherTest extends IntegrationTest {

	@Autowired
	EpisodePublisher publisher;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("공개 시각 전에는 아무것도 바꾸지 않는다")
	void doesNothingBeforePublishTime() {
		assertThat(this.publisher.publishDue()).isZero();
		assertThat(outboxCount()).isZero();
	}

	@Test
	@DisplayName("공개 시각이 지난 회차를 PUBLISHED로 바꾸고 같은 트랜잭션에 공개 이벤트를 남긴다")
	void publishesDueEpisodeWithOutboxEvent() {
		this.clock.set(Instant.parse("2026-11-27T13:00:00Z"));

		assertThat(this.publisher.publishDue()).isEqualTo(1);

		assertThat(this.jdbc.sql("SELECT status FROM episode WHERE id = 3").query(String.class).single())
			.isEqualTo("PUBLISHED");
		assertThat(this.jdbc.sql("""
				SELECT CONCAT(event_type, ':', aggregate_id, ':', JSON_EXTRACT(payload, '$.seriesId'))
				FROM outbox_event
				""").query(String.class).list()).containsExactly("EPISODE_PUBLISHED:3:1");
	}

	@Test
	@DisplayName("다시 실행해도 이벤트는 한 번만 남는다")
	void isIdempotent() {
		this.clock.set(Instant.parse("2026-11-27T13:00:00Z"));
		this.publisher.publishDue();

		assertThat(this.publisher.publishDue()).isZero();
		assertThat(outboxCount()).isEqualTo(1);
	}

	private int outboxCount() {
		return this.jdbc.sql("SELECT COUNT(*) FROM outbox_event").query(Integer.class).single();
	}

}
