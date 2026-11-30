package com.study.serial.catalog;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;

class AdminEpisodeTest extends IntegrationTest {

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("회차를 예약 등록하면 다음 회차 번호를 받고 통계 행도 함께 생긴다")
	void registersNextEpisode() {
		assertThat(post("""
				{"seriesId": 1, "title": "4화", "price": 300, "publishAt": "2026-12-04T13:00:00Z"}
				""")).hasStatus(201).headers().containsHeader("Location");

		assertThat(this.jdbc.sql("SELECT episode_no, status FROM episode WHERE series_id = 1 AND episode_no = 4")
			.query((rs, i) -> rs.getInt(1) + rs.getString(2))
			.single()).isEqualTo("4SCHEDULED");
		assertThat(this.jdbc.sql("""
				SELECT COUNT(*) FROM episode_stat st JOIN episode e ON e.id = st.episode_id
				WHERE e.series_id = 1 AND e.episode_no = 4
				""").query(Integer.class).single()).isEqualTo(1);
	}

	@Test
	@DisplayName("공개 시각은 현재보다 뒤의 분 단위 시각이어야 한다. 정각이 아니어도 된다")
	void rejectsPastOrSubMinutePublishTime() {
		assertThat(post("""
				{"seriesId": 1, "title": "4화", "price": 0, "publishAt": "2026-11-27T11:00:00Z"}
				""")).hasStatus(400);
		assertThat(post("""
				{"seriesId": 1, "title": "4화", "price": 0, "publishAt": "2026-12-04T13:30:15Z"}
				""")).hasStatus(400);
		assertThat(post("""
				{"seriesId": 1, "title": "4화", "price": 0, "publishAt": "2026-12-04T13:30:00Z"}
				""")).hasStatus(201);
	}

	@Test
	@DisplayName("요청 값 검증과 없는 작품")
	void validatesRequest() {
		assertThat(post("""
				{"seriesId": 1, "title": " ", "price": 0, "publishAt": "2026-12-04T13:00:00Z"}
				""")).hasStatus(400).bodyJson().extractingPath("$.code").isEqualTo("INVALID_REQUEST");
		assertThat(post("""
				{"seriesId": 999, "title": "1화", "price": 0, "publishAt": "2026-12-04T13:00:00Z"}
				""")).hasStatus(404);
	}

	private org.springframework.test.web.servlet.assertj.MvcTestResult post(String body) {
		return this.mvc.post().uri("/admin/episodes").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
	}

}
