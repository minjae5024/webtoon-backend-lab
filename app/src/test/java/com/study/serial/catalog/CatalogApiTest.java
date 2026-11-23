package com.study.serial.catalog;

import java.time.Instant;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogApiTest extends IntegrationTest {

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("요일로 작품 목록을 거르고, 마지막 공개 시각에는 아직 공개되지 않은 회차를 넣지 않는다")
	void listsSeriesByDay() {
		assertThat(this.mvc.get().uri("/series?day=FRI")).hasStatusOk()
			.bodyJson()
			.isLenientlyEqualTo("""
					{"items": [{"id": 1, "publishDay": "FRI", "lastPublishedAt": "2026-11-20T13:00:00Z"}],
					 "hasNext": false}
					""");
	}

	@Test
	@DisplayName("잘못된 요일 값은 400이다")
	void rejectsUnknownDay() {
		assertThat(this.mvc.get().uri("/series?day=XYZ")).hasStatus(400);
	}

	@Test
	@DisplayName("목록은 다음 쪽이 있는지 알려 준다")
	void paginatesSeries() {
		assertThat(this.mvc.get().uri("/series?size=1")).bodyJson()
			.isLenientlyEqualTo("""
					{"items": [{"id": 1}], "page": 0, "size": 1, "hasNext": true}
					""");
		assertThat(this.mvc.get().uri("/series?size=1&page=1")).bodyJson()
			.isLenientlyEqualTo("""
					{"items": [{"id": 2}], "page": 1, "size": 1, "hasNext": false}
					""");
	}

	@Test
	@DisplayName("공개 시각 전의 회차는 목록에 없고, 시각이 지나면 상태 전환 전이라도 보인다")
	void episodesBecomeVisibleAtPublishTime() {
		assertThat(this.mvc.get().uri("/series/1/episodes")).bodyJson()
			.extractingPath("$.items[*].episodeNo")
			.isEqualTo(java.util.List.of(2, 1));

		this.clock.set(Instant.parse("2026-11-27T13:00:00Z"));

		assertThat(this.jdbc.sql("SELECT status FROM episode WHERE id = 3").query(String.class).single())
			.isEqualTo("SCHEDULED");
		assertThat(this.mvc.get().uri("/series/1/episodes")).bodyJson()
			.extractingPath("$.items[*].episodeNo")
			.isEqualTo(java.util.List.of(3, 2, 1));
	}

	@Test
	@DisplayName("없는 작품은 404다")
	void unknownSeries() {
		assertThat(this.mvc.get().uri("/series/999")).hasStatus(404).bodyJson().extractingPath("$.code")
			.isEqualTo("NOT_FOUND");
		assertThat(this.mvc.get().uri("/series/999/episodes")).hasStatus(404);
	}

	@Test
	@DisplayName("회차 본문은 X-Member-Id가 필요하다")
	void episodeRequiresMember() {
		assertThat(this.mvc.get().uri("/episodes/1")).hasStatus(401).bodyJson().extractingPath("$.code")
			.isEqualTo("MEMBER_ID_REQUIRED");
		assertThat(this.mvc.get().uri("/episodes/1").header("X-Member-Id", "abc")).hasStatus(401);
	}

	@Test
	@DisplayName("무료 회차는 본문 주소를 준다")
	void freeEpisode() {
		assertThat(this.mvc.get().uri("/episodes/1").header("X-Member-Id", "7")).hasStatusOk()
			.bodyJson()
			.isLenientlyEqualTo("""
					{"id": 1, "locked": false, "contentUrl": "/content/1/1"}
					""");
	}

	@Test
	@DisplayName("유료 회차는 구매 전에는 402와 함께 잠기고, 구매 후에는 본문 주소를 준다")
	void paidEpisodeNeedsPurchase() {
		assertThat(this.mvc.get().uri("/episodes/2").header("X-Member-Id", "7")).hasStatus(402)
			.bodyJson()
			.isLenientlyEqualTo("""
					{"id": 2, "price": 300, "locked": true, "contentUrl": null}
					""");

		this.fixtures.purchase(7, 2, 300);

		assertThat(this.mvc.get().uri("/episodes/2").header("X-Member-Id", "7")).hasStatusOk()
			.bodyJson()
			.isLenientlyEqualTo("""
					{"id": 2, "locked": false, "contentUrl": "/content/1/2"}
					""");
	}

	@Test
	@DisplayName("공개 전 회차의 본문은 404다")
	void futureEpisodeIsHidden() {
		assertThat(this.mvc.get().uri("/episodes/3").header("X-Member-Id", "7")).hasStatus(404);
	}

	@Test
	@DisplayName("오늘 공개분은 KST 0시부터 지금까지 공개된 회차다")
	void todayUsesServiceTimeZone() {
		// 2026-11-27 22:30 KST. KST 기준 오늘 0시는 2026-11-26 15:00 UTC다.
		this.clock.set(Instant.parse("2026-11-27T13:30:00Z"));
		this.fixtures.episode(4, 2, 1, 0, "2026-11-26T14:00:00Z"); // 11-26 23:00 KST, 어제

		assertThat(this.mvc.get().uri("/updates/today")).hasStatusOk()
			.bodyJson()
			.extractingPath("$[*].id")
			.isEqualTo(java.util.List.of(3));
	}

}
