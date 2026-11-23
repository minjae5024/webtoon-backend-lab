package com.study.serial.engagement;

import java.time.LocalDate;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class LikeTest extends IntegrationTest {

	@Autowired
	LikeCountReconciler reconciler;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("좋아요는 회원마다 한 번만 세고, 취소하면 줄어든다")
	void togglesLike() {
		assertThat(this.mvc.post().uri("/episodes/1/like").header("X-Member-Id", "7")).bodyJson()
			.isLenientlyEqualTo("""
					{"episodeId": 1, "liked": true, "likeCount": 1}
					""");
		assertThat(this.mvc.post().uri("/episodes/1/like").header("X-Member-Id", "7")).bodyJson()
			.extractingPath("$.likeCount")
			.isEqualTo(1);
		this.mvc.post().uri("/episodes/1/like").header("X-Member-Id", "8").exchange();

		assertThat(this.mvc.delete().uri("/episodes/1/like").header("X-Member-Id", "7")).bodyJson()
			.isLenientlyEqualTo("""
					{"liked": false, "likeCount": 1}
					""");
		assertThat(this.mvc.delete().uri("/episodes/1/like").header("X-Member-Id", "7")).bodyJson()
			.extractingPath("$.likeCount")
			.isEqualTo(1);
	}

	@Test
	@DisplayName("공개 전 회차에는 좋아요를 누를 수 없다")
	void cannotLikeFutureEpisode() {
		assertThat(this.mvc.post().uri("/episodes/3/like").header("X-Member-Id", "7")).hasStatus(404);
	}

	@Test
	@DisplayName("대조 보정 작업은 원본 행 수와 다른 좋아요 수만 고친다")
	void reconcilesDriftedCounts() throws Exception {
		this.mvc.post().uri("/episodes/1/like").header("X-Member-Id", "7").exchange();
		this.mvc.post().uri("/episodes/1/like").header("X-Member-Id", "8").exchange();
		this.jdbc.sql("UPDATE episode_stat SET like_count = 99 WHERE episode_id = 1").update();
		this.jdbc.sql("UPDATE episode_stat SET like_count = 4 WHERE episode_id = 2").update();

		long fixed = this.reconciler.reconcile(LocalDate.of(2026, 11, 27));

		assertThat(fixed).isEqualTo(2);
		assertThat(this.jdbc.sql("SELECT like_count FROM episode_stat ORDER BY episode_id").query(Long.class).list())
			.containsExactly(2L, 0L, 0L);
	}

}
