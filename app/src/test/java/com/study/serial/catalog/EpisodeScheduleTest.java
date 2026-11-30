package com.study.serial.catalog;

import java.time.Instant;

import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 회차 일정을 등록하거나 바꿀 때의 규칙과 캐시 무효화. (ADR 0017)
 * 작품 3의 2화(회차 32)가 12:30 UTC에, 작품 1의 3화(회차 3)가 13:00 UTC에 공개된다. 시각은 12:20 UTC에서 시작한다.
 */
class EpisodeScheduleTest extends IntegrationTest {

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
		this.fixtures.series(3, "FRI");
		this.fixtures.episode(31, 3, 1, 0, "2026-11-20T12:30:00Z");
		this.fixtures.episode(32, 3, 2, 300, "2026-11-27T12:30:00Z");
		this.cacheSettings.setStrategy(CacheStrategy.LOCK);
		this.clock.set(Instant.parse("2026-11-27T12:20:00Z"));
	}

	@Test
	@DisplayName("공개 시각을 바꾸면 그 작품과 그날의 일정 캐시를 지워, 바꾸기 전에 캐시한 값과 관계없이 바뀐 시각에 보인다")
	void rescheduleIsVisibleAtNewTime() throws Exception {
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(1);
		assertThat(CatalogPages.todayIds(this.mvc)).isEmpty();
		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(404);
		assertThat(this.redis.hasKey("catalog:schedule:3")).isTrue();

		assertThat(patch(32, "2026-11-27T12:45:00Z")).hasStatus(204);

		assertThat(this.redis.hasKey("catalog:schedule:3")).isFalse();
		assertThat(this.redis.hasKey("catalog:episode-row:32")).isFalse();
		assertThat(this.redis.hasKey("catalog:day:2026-11-27")).isFalse();

		this.clock.set(Instant.parse("2026-11-27T12:30:30Z"));
		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(404);
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(1);
		assertThat(CatalogPages.todayIds(this.mvc)).isEmpty();

		this.clock.set(Instant.parse("2026-11-27T12:45:00Z"));
		assertThat(CatalogPages.episode(this.mvc, 32)).hasStatus(402);
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(2, 1);
		assertThat(CatalogPages.todayIds(this.mvc)).containsExactly(32);
	}

	@Test
	@DisplayName("분 단위로 등록한 회차는 그 작품의 일정 캐시를 지우고, 공개 시각에 목록에 보인다")
	void registrationEvictsSeriesSchedule() throws Exception {
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(1);
		assertThat(this.redis.hasKey("catalog:schedule:3")).isTrue();

		assertThat(post(3, "2026-11-27T12:41:00Z")).hasStatus(201);
		assertThat(this.redis.hasKey("catalog:schedule:3")).isFalse();

		this.clock.set(Instant.parse("2026-11-27T12:41:00Z"));
		assertThat(CatalogPages.episodeNos(this.mvc, 3)).containsExactly(3, 2, 1);
	}

	@Test
	@DisplayName("공개 2분 전부터는 등록하거나 공개 시각을 바꿀 수 없다")
	void rejectsChangesInsideTheLead() {
		this.clock.set(Instant.parse("2026-11-27T12:28:30Z"));

		assertThat(patch(32, "2026-11-27T12:50:00Z")).hasStatus(409);
		assertThat(post(2, "2026-11-27T12:30:00Z")).hasStatus(400);
		assertThat(post(2, "2026-11-27T12:31:00Z")).hasStatus(201);
	}

	@Test
	@DisplayName("같은 작품에서 회차 번호 순서와 공개 순서가 같아야 한다")
	void keepsEpisodeOrder() {
		// 작품 3의 다음 회차가 2화(12:30)보다 먼저 공개될 수 없다
		assertThat(post(3, "2026-11-27T12:25:00Z")).hasStatus(409);
		assertThat(post(3, "2026-11-27T12:30:00Z")).hasStatus(201);
		// 작품 1에 4화(14:00)가 생기면 3화를 그보다 늦출 수 없다
		assertThat(post(1, "2026-11-27T14:00:00Z")).hasStatus(201);
		assertThat(patch(3, "2026-11-27T14:30:00Z")).hasStatus(409);
		assertThat(patch(3, "2026-11-27T14:00:00Z")).hasStatus(204);
	}

	@Test
	@DisplayName("공개 시각은 분 단위여야 하고, 이미 공개된 회차는 바꿀 수 없다")
	void validatesPublishTime() {
		assertThat(post(3, "2026-11-27T12:41:30Z")).hasStatus(400);
		assertThat(patch(31, "2026-11-27T12:50:00Z")).hasStatus(409);
		assertThat(patch(999, "2026-11-27T12:50:00Z")).hasStatus(404);
	}

	private MvcTestResult post(long seriesId, String publishAt) {
		return this.mvc.post()
			.uri("/admin/episodes")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"seriesId": %d, "title": "새 회차", "price": 300, "publishAt": "%s"}
					""".formatted(seriesId, publishAt))
			.exchange();
	}

	private MvcTestResult patch(long episodeId, String publishAt) {
		return this.mvc.patch()
			.uri("/admin/episodes/" + episodeId)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"publishAt": "%s"}
					""".formatted(publishAt))
			.exchange();
	}

}
