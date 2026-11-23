package com.study.serial.comment;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

class CommentApiTest extends IntegrationTest {

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("댓글은 판별을 기다리지 않고 PENDING으로 저장되어 바로 보인다")
	void createsPendingComment() {
		assertThat(post(1, "이번 화 재밌어요")).hasStatus(201).bodyJson().extractingPath("$.status").isEqualTo("PENDING");

		assertThat(this.mvc.get().uri("/episodes/1/comments")).bodyJson()
			.extractingPath("$[0].content")
			.isEqualTo("이번 화 재밌어요");
	}

	@Test
	@DisplayName("판별 전 댓글을 숨기도록 설정하면 승인된 댓글만 보인다")
	void hidesPendingWhenConfigured() {
		post(1, "판별 전");
		this.moderationSettings.setShowPending(false);

		assertThat(this.mvc.get().uri("/episodes/1/comments")).bodyJson().isEqualTo("[]");
	}

	@Test
	@DisplayName("외부 링크가 든 댓글은 판별 없이 바로 막고 목록에 보이지 않는다")
	void blocksLinksImmediately() {
		assertThat(post(1, "여기서 무료로 보세요 https://example.com")).hasStatus(201)
			.bodyJson()
			.extractingPath("$.status")
			.isEqualTo("BLOCKED");

		assertThat(this.mvc.get().uri("/episodes/1/comments")).bodyJson().isEqualTo("[]");
	}

	@Test
	@DisplayName("검증: 회원 없음, 빈 댓글, 너무 긴 댓글, 공개 전 회차")
	void validates() {
		assertThat(this.mvc.post()
			.uri("/episodes/1/comments")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"content\": \"안녕\"}")).hasStatus(401);
		assertThat(post(1, " ")).hasStatus(400);
		assertThat(post(1, "가".repeat(501))).hasStatus(400);
		assertThat(post(3, "공개 전")).hasStatus(404);
	}

	private MvcTestResult post(long episodeId, String content) {
		return this.mvc.post()
			.uri("/episodes/{id}/comments", episodeId)
			.header("X-Member-Id", "7")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"content\": \"" + content + "\"}")
			.exchange();
	}

}
