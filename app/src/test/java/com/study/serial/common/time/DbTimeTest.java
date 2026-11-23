package com.study.serial.common.time;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DbTimeTest {

	private static final Instant PUBLISH = Instant.parse("2026-11-27T13:00:00Z");

	@Test
	@DisplayName("시계의 시간대와 상관없이 지금을 UTC 벽시계 값으로 준다")
	void nowIsUtcWallClock() {
		Clock seoul = Clock.fixed(PUBLISH, ZoneId.of("Asia/Seoul"));
		assertThat(DbTime.now(seoul)).isEqualTo(LocalDateTime.of(2026, 11, 27, 13, 0));
	}

	@Test
	@DisplayName("Instant와 UTC 시각 사이를 오가도 값이 그대로다")
	void roundTrips() {
		assertThat(DbTime.fromInstant(PUBLISH)).isEqualTo(LocalDateTime.of(2026, 11, 27, 13, 0));
		assertThat(DbTime.toInstant(DbTime.fromInstant(PUBLISH))).isEqualTo(PUBLISH);
		assertThat(DbTime.toInstant(null)).isNull();
	}

}
