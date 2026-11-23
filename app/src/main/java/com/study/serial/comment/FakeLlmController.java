package com.study.serial.comment;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * CLOVA Studio 응답 형식을 흉내 내는 가짜 판별 서버. 부하 테스트와 장애 주입에서 실제 API 대신 쓴다.
 * app.fake-llm.enabled=true인 인스턴스에서만 켜지고, 지연과 실패율을 실행 중에 바꿀 수 있다.
 * 분류는 단어 규칙이라 정확도 측정에는 쓰지 않는다.
 */
@RestController
@ConditionalOnBooleanProperty(name = "app.fake-llm.enabled")
class FakeLlmController {

	static final Pattern LINE = Pattern.compile("^\\[(\\d+)] (.*)$", Pattern.MULTILINE);

	private final JsonMapper json;

	private volatile Duration latency = Duration.ZERO;

	private volatile double failureRate;

	FakeLlmController(JsonMapper json) {
		this.json = json;
	}

	@PostMapping("/fake-llm/v3/chat-completions/{model}")
	ResponseEntity<Map<String, Object>> chat(@PathVariable String model, @RequestBody String body)
			throws InterruptedException {
		if (!this.latency.isZero()) {
			Thread.sleep(this.latency);
		}
		if (ThreadLocalRandom.current().nextDouble() < this.failureRate) {
			return ResponseEntity.status(503).body(Map.of("status", Map.of("code", "50300", "message", "fake failure")));
		}
		JsonNode messages = this.json.readTree(body).path("messages");
		String input = messages.get(messages.size() - 1).path("content").asString("");
		List<String> lines = new ArrayList<>();
		Matcher m = LINE.matcher(input);
		while (m.find()) {
			lines.add("{\"id\": " + m.group(1) + ", \"label\": \"" + classify(m.group(2)) + "\"}");
		}
		return ResponseEntity.ok(Map.of("status", Map.of("code", "20000", "message", "OK"), "result",
				Map.of("message", Map.of("role", "assistant", "content", String.join("\n", lines)), "usage",
						Map.of("promptTokens", input.length(), "completionTokens", lines.size() * 12))));
	}

	/** 장애 주입: 응답 지연(ms)과 실패율(0~1)을 바꾼다. 외부에서는 nginx가 /admin을 막는다. */
	@PostMapping("/admin/fake-llm")
	Map<String, Object> configure(@RequestParam(defaultValue = "0") long latencyMs,
			@RequestParam(defaultValue = "0") double failureRate) {
		this.latency = Duration.ofMillis(latencyMs);
		this.failureRate = failureRate;
		return Map.of("latencyMs", latencyMs, "failureRate", failureRate);
	}

	static String classify(String text) {
		if (containsAny(text, "example.", "부업", "코인", "수익", "링크", "이벤트")) {
			return "ad";
		}
		if (containsAny(text, "바닥", "쓰레기", "한심", "바보", "접어라", "수준", "허접", "창피")) {
			return "abuse";
		}
		if (containsAny(text, "스포", "결말", "죽", "정체", "흑막")) {
			return "spoiler";
		}
		if (containsAny(text, "아쉽", "아쉬", "별로", "지루", "늘어", "부족")) {
			return "criticism";
		}
		return "normal";
	}

	private static boolean containsAny(String text, String... words) {
		for (String word : words) {
			if (text.contains(word)) {
				return true;
			}
		}
		return false;
	}

}
