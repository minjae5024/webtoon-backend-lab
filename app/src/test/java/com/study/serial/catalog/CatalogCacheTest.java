package com.study.serial.catalog;

import java.time.Instant;
import java.util.List;

import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 공개 시각이 작품마다 분 단위로 다를 때의 캐시를 확인한다. (ADR 0017)
 * 기본 데이터: 작품 3의 2화(회차 32)가 12:30 UTC(21:30 KST)에, 작품 1의 3화(회차 3)가 13:00 UTC(22:00 KST)에 공개된다.
 * 둘 다 금요일 작품이다. 시각은 12:29:30 UTC에서 시작한다.
 */
class CatalogCacheTest extends IntegrationTest {

	static final Instant BEFORE = Instant.parse("2026-11-27T12:29:30Z");

	static final Instant PUBLISH = Instant.parse("2026-11-27T12:30:00Z");

	@Autowired
	CatalogPrewarmer prewarmer;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
		this.fixtures.series(3, "FRI");
		this.fixtures.episode(31, 3, 1, 0, "2026-11-20T12:30:00Z");
		this.fixtures.episode(32, 3, 2, 300, "2026-11-27T12:30:00Z");
		this.clock.set(BEFORE);
	}

	@ParameterizedTest
	@EnumSource(value = CacheStrategy.class, names = { "TTL", "LOCK", "PREWARM" })
	@DisplayName("분 단위 공개: 공개 30초 전에 캐시를 채웠어도 공개 시각이 되면 목록·오늘 공개·작품 목록·본문에 새 회차가 보인다")
	void minutePublishIsVisibleAtPublishTime(CacheStrategy strategy) throws Exception {
		this.cacheSettings.setStrategy(strategy);
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(1);
		assertThat(CatalogPages.todayIds(this.mvc)).isEmpty();
		assertThat(CatalogPages.lastPublishedAt(this.mvc, "FRI", 3)).isEqualTo("2026-11-20T12:30:00Z");
		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(404);

		this.clock.set(PUBLISH);

		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(2, 1);
		assertThat(CatalogPages.todayIds(this.mvc)).containsExactly(32);
		assertThat(CatalogPages.lastPublishedAt(this.mvc, "FRI", 3)).isEqualTo("2026-11-27T12:30:00Z");
		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(402);
	}

	@Test
	@DisplayName("한 작품의 회차가 공개돼도 다른 작품의 목록 캐시는 그대로 쓴다")
	void publishOfOneSeriesKeepsOtherSeriesCache() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.LOCK);
		assertThat(CatalogPages.episodeNos(this.mvc, 1)).containsExactly(2, 1);
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(1);
		assertThat(this.redis.hasKey("catalog:episodes:1:v2:0:20")).isTrue();

		// DB에서 지워도 나가는지로 캐시에서 읽었음을 확인한다
		this.jdbc.sql("DELETE FROM episode WHERE series_id = 1").update();
		this.clock.set(PUBLISH.plusSeconds(5));

		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(2, 1);
		assertThat(CatalogPages.episodeNos(this.mvc, 1)).containsExactly(2, 1);
		assertThat(this.redis.hasKey("catalog:episodes:3:v2:0:20")).isTrue();
	}

	@Test
	@DisplayName("공개 전에는 캐시에 본문 주소가 들어 있어도 어떤 응답에도 나가지 않는다")
	void unpublishedEpisodeNeverLeaks() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.PREWARM);
		this.clock.set(Instant.parse("2026-11-27T12:29:10Z"));
		assertThat(this.prewarmer.prewarmUpcoming()).isPositive();
		assertThat(this.redis.opsForValue().get("catalog:episode-row:32")).contains("/content/3/2");

		this.clock.set(PUBLISH.minusSeconds(1));

		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(404);
		for (String uri : List.of("/series/3/episodes", "/series/3/episodes?size=100", "/updates/today", "/series?day=FRI",
				"/series", "/series/3")) {
			String body = this.mvc.get().uri(uri).exchange().getResponse().getContentAsString();
			assertThat(body).as(uri)
				.doesNotContain("\"id\":32")
				.doesNotContain("/content/3/2")
				.doesNotContain("2026-11-27T12:30:00Z");
		}
	}

	@Test
	@DisplayName("사전 적재: 공개 1분 전에 그 작품의 새 버전 키를 채우고, 공개 순간에는 DB 없이 나간다")
	void prewarmFillsNextVersionBeforePublish() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.PREWARM);
		this.clock.set(Instant.parse("2026-11-27T12:29:05Z"));

		// 작품 3의 일정, 새 버전(v2) 목록 첫 쪽, 회차 행, 작품 정보, 그날 일정. 13:00 공개분은 아직 1분보다 멀다
		assertThat(this.prewarmer.prewarmUpcoming()).isEqualTo(5);
		// 공개까지 55초 + 캐시 TTL 60초
		assertThat(this.redis.getExpire("catalog:episodes:3:v2:0:20")).isBetween(100L, 115L);

		this.jdbc.sql("DELETE FROM episode WHERE series_id = 3").update();
		this.jdbc.sql("DELETE FROM series WHERE id = 3").update();
		this.clock.set(PUBLISH.plusSeconds(1));

		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(402);
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(2, 1);
		assertThat(CatalogPages.todayIds(this.mvc)).containsExactly(32);
	}

	@Test
	@DisplayName("사전 적재는 멱등이다: 다시 돌면 채운 키를 건드리지 않고, 공개까지 1분보다 많이 남은 회차는 채우지 않는다")
	void prewarmIsIdempotent() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.PREWARM);
		this.clock.set(Instant.parse("2026-11-27T12:28:30Z"));
		assertThat(this.prewarmer.prewarmUpcoming()).isZero();

		this.clock.set(Instant.parse("2026-11-27T12:29:05Z"));
		assertThat(this.prewarmer.prewarmUpcoming()).isEqualTo(5);
		String filled = this.redis.opsForValue().get("catalog:episodes:3:v2:0:20");

		this.clock.set(Instant.parse("2026-11-27T12:29:15Z"));
		assertThat(this.prewarmer.prewarmUpcoming()).isZero();
		assertThat(this.redis.opsForValue().get("catalog:episodes:3:v2:0:20")).isEqualTo(filled);
	}

	@Test
	@DisplayName("PREWARM이 아니면 사전 적재는 아무것도 하지 않는다")
	void prewarmIsNoOpForOtherStrategies() {
		this.cacheSettings.setStrategy(CacheStrategy.LOCK);
		this.clock.set(Instant.parse("2026-11-27T12:29:05Z"));

		assertThat(this.prewarmer.prewarmUpcoming()).isZero();
	}

	@Test
	@DisplayName("목록 응답의 max-age는 다음 공개까지 남은 시간을 넘지 않는다")
	void maxAgeStopsAtNextPublish() {
		this.cacheSettings.setStrategy(CacheStrategy.LOCK);

		assertThat(this.mvc.get().uri("/series/3/episodes")).headers().hasValue("Cache-Control", "max-age=30, public");
		assertThat(this.mvc.get().uri("/updates/today")).headers().hasValue("Cache-Control", "max-age=30, public");
		assertThat(this.mvc.get().uri("/series?day=FRI")).headers().hasValue("Cache-Control", "max-age=30, public");
		// 작품 1의 다음 공개는 30분 뒤라 캐시 TTL(60초)이 상한이다
		assertThat(this.mvc.get().uri("/series/1/episodes")).headers().hasValue("Cache-Control", "max-age=60, public");
	}

	@Test
	@DisplayName("캐시에서 꺼낸 응답도 DB에서 읽은 응답과 같은 모양이다")
	void cachedResponseKeepsShape() throws Exception {
		this.cacheSettings.setStrategy(CacheStrategy.TTL);
		for (String uri : List.of("/series/1/episodes", "/series?day=FRI", "/updates/today", "/series/1")) {
			String first = this.mvc.get().uri(uri).exchange().getResponse().getContentAsString();
			String second = this.mvc.get().uri(uri).exchange().getResponse().getContentAsString();
			assertThat(second).as(uri).isEqualTo(first);
		}
	}

}
