package com.study.serial.comment;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;

import com.study.serial.support.IntegrationTest;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 판별 작업이 LLM의 지연과 실패를 어떻게 견디는지 확인한다. CLOVA Studio 대신 테스트 안의 가짜 서버를 부른다.
 */
class ModerationWorkerTest extends IntegrationTest {

	static final JsonMapper JSON = JsonMapper.builder().build();

	enum Mode {

		OK, SLOW, ERROR, FIRST_ONLY

	}

	@Autowired
	ModerationWorker worker;

	@Autowired
	CommentService comments;

	HttpServer server;

	volatile Mode mode = Mode.OK;

	final AtomicInteger requests = new AtomicInteger();

	@BeforeEach
	void setUp() throws IOException {
		this.fixtures.fridaySeries();
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/v3/chat-completions/", exchange -> {
			this.requests.incrementAndGet();
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			if (this.mode == Mode.SLOW) {
				sleep(1500);
			}
			int status = this.mode == Mode.ERROR ? 500 : 200;
			byte[] response = (this.mode == Mode.ERROR ? "{\"status\":{\"code\":\"50000\"}}" : reply(body))
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		this.server.start();
		this.moderationSettings.setBaseUrl("http://127.0.0.1:" + this.server.getAddress().getPort());
	}

	@AfterEach
	void tearDown() {
		this.server.stop(0);
	}

	@Test
	@DisplayName("판별 결과에 따라 승인·차단하고, 묶음 하나를 한 번의 호출로 보낸다")
	void appliesLabels() {
		long normal = comment("다음 화도 기대돼요");
		long ad = comment("부업으로 월 300 버는 법 알려 드림");
		long abuse = comment("작가 수준 진짜 바닥이네");

		assertThat(this.worker.moderatePending()).isEqualTo(3);

		assertThat(this.requests).hasValue(1);
		assertThat(status(normal)).isEqualTo("APPROVED");
		assertThat(status(ad)).isEqualTo("BLOCKED:AD");
		assertThat(status(abuse)).isEqualTo("BLOCKED:ABUSE");
	}

	@Test
	@DisplayName("LLM이 시간 안에 답하지 않으면 댓글은 PENDING으로 남고, 작업은 시간 제한만큼만 기다린다")
	void leavesPendingOnTimeout() {
		this.mode = Mode.SLOW;
		long id = comment("느린 판별");

		long started = System.nanoTime();
		assertThat(this.worker.moderatePending()).isZero();

		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(1200));
		assertThat(status(id)).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("실패가 이어지면 서킷이 열려 호출을 멈추고, 시간이 지나 회복되면 남은 댓글을 판별한다")
	void opensCircuitAndRecovers() throws Exception {
		this.mode = Mode.ERROR;
		for (int i = 0; i < 3; i++) {
			comment("댓글 " + i);
		}
		for (int i = 0; i < 5; i++) {
			this.worker.moderatePending();
		}
		assertThat(this.circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

		int before = this.requests.get();
		this.worker.moderatePending();
		assertThat(this.requests).hasValue(before);

		this.mode = Mode.OK;
		Thread.sleep(400);
		assertThat(this.worker.moderatePending()).isEqualTo(3);
		assertThat(this.jdbc.sql("SELECT COUNT(*) FROM episode_comment WHERE moderation_status = 'PENDING'")
			.query(Integer.class)
			.single()).isZero();
	}

	@Test
	@DisplayName("응답에 빠진 댓글은 사람이 검토하도록 넘긴다")
	void sendsUnclassifiedToReview() {
		this.mode = Mode.FIRST_ONLY;
		long first = comment("첫 댓글");
		long second = comment("둘째 댓글");

		this.worker.moderatePending();

		assertThat(status(first)).isEqualTo("APPROVED");
		assertThat(status(second)).isEqualTo("NEEDS_REVIEW:NOT_CLASSIFIED");
	}

	@Test
	@DisplayName("댓글 작성은 LLM을 부르지 않는다")
	void creatingCommentDoesNotCallLlm() {
		this.mode = Mode.SLOW;

		comment("작성만");

		assertThat(this.requests).hasValue(0);
	}

	/** 요청의 마지막 메시지에서 "[번호] 댓글" 줄을 읽어 CLOVA Studio 응답 형식으로 분류를 돌려준다. */
	private String reply(String requestBody) {
		var messages = JSON.readTree(requestBody).path("messages");
		String input = messages.get(messages.size() - 1).path("content").asString("");
		Matcher m = FakeLlmController.LINE.matcher(input);
		List<String> lines = new ArrayList<>();
		while (m.find()) {
			lines.add("{\"id\": " + m.group(1) + ", \"label\": \"" + FakeLlmController.classify(m.group(2)) + "\"}");
			if (this.mode == Mode.FIRST_ONLY) {
				break;
			}
		}
		return JSON.writeValueAsString(Map.of("status", Map.of("code", "20000", "message", "OK"), "result",
				Map.of("message", Map.of("role", "assistant", "content", String.join("\n", lines)))));
	}

	private long comment(String text) {
		return this.comments.create(7, 1, text).id();
	}

	private String status(long commentId) {
		return this.jdbc.sql("SELECT CONCAT_WS(':', moderation_status, moderation_reason) FROM episode_comment WHERE id = ?")
			.param(commentId)
			.query(String.class)
			.single();
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
