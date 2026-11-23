package com.study.serial.catalog;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 공개 직전에 만든 캐시가 공개 뒤에도 쓰이는지를 방식별로 확인한다.
 * 기본 데이터에서 3화는 2026-11-27 13:00 UTC(22:00 KST)에 공개된다.
 */
class CatalogCacheTest extends IntegrationTest {

	@Autowired
	CatalogPrewarmer prewarmer;

	@BeforeEach
	void setUp() throws Exception {
		this.fixtures.fridaySeries();
		this.clock.set(Instant.parse("2026-11-27T12:59:30Z"));
	}

	@Test
	@DisplayName("TTL: 공개 30초 전에 만든 목록이 공개 뒤에도 TTL 동안 그대로 보인다 (기준선의 문제)")
	void ttlServesStaleListAfterPublish() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.TTL);
		assertThat(todayIds()).isEmpty();
		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(404);

		this.clock.set(Instant.parse("2026-11-27T13:00:05Z"));

		assertThat(todayIds()).isEmpty();
		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(404);
	}

	@Test
	@DisplayName("PREWARM: 정각이 지나면 공개 구간이 바뀌어 새 키를 읽는다")
	void prewarmSwitchesWindowAtPublishTime() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.PREWARM);
		assertThat(todayIds()).isEmpty();
		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(404);

		this.clock.set(Instant.parse("2026-11-27T13:00:05Z"));

		assertThat(todayIds()).containsExactly(3);
		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(402);
	}

	@Test
	@DisplayName("PREWARM: 미리 채운 항목은 공개 순간에 DB를 읽지 않고 나간다")
	void prewarmedEntriesServeWithoutDatabase() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.PREWARM);
		this.clock.set(Instant.parse("2026-11-27T12:59:00Z"));

		// 오늘 공개분, 금요일 목록, 공개되는 회차 1개 × 3
		assertThat(this.prewarmer.prewarmNextWindow()).isEqualTo(5);

		// DB에서 지워도 캐시에서 나가는지로 미리 채워졌음을 확인한다
		this.jdbc.sql("DELETE FROM episode WHERE id = 3").update();
		this.clock.set(Instant.parse("2026-11-27T13:00:01Z"));

		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(402);
		assertThat(todayIds()).containsExactly(3);
		assertThat(this.mvc.get().uri("/series/1/episodes")).bodyJson()
			.extractingPath("$.items[*].episodeNo")
			.isEqualTo(List.of(3, 2, 1));
		assertThat(this.redis.getExpire("catalog:w" + Instant.parse("2026-11-27T13:00:00Z").getEpochSecond() / 3600
				+ ":today")).isGreaterThan(Duration.ofSeconds(60).toSeconds());
	}

	@Test
	@DisplayName("PREWARM이 아니면 사전 적재는 아무것도 하지 않는다")
	void prewarmIsNoOpForOtherStrategies() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.LOCK);

		assertThat(this.prewarmer.prewarmNextWindow()).isZero();
	}

	@Test
	@DisplayName("캐시에서 꺼낸 응답도 DB에서 읽은 응답과 같은 모양이다")
	void cachedResponseKeepsShape() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.TTL);
		String first = this.mvc.get().uri("/series/1/episodes").exchange().getResponse().getContentAsString();
		String second = this.mvc.get().uri("/series/1/episodes").exchange().getResponse().getContentAsString();

		assertThat(second).isEqualTo(first);
	}

	/** 오늘 공개분을 한 번 요청하고 회차 번호 목록을 돌려준다. */
	private List<Integer> todayIds() throws Exception {
		String body = this.mvc.get().uri("/updates/today").exchange().getResponse().getContentAsString();
		return JsonMapper.builder().build().readTree(body).valueStream().map(node -> node.get("id").asInt()).toList();
	}

}
