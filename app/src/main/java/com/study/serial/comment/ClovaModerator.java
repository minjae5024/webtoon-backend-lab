package com.study.serial.comment;

import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * CLOVA Studio Chat Completions v3로 댓글 묶음을 한 번에 판별한다.
 * 응답에서 JSON 객체를 모두 찾아 {"id", "label"}을 읽는다. 모델은 지시와 달리 객체를 여러 줄에 걸쳐 쓰기도 한다.
 */
@Component
class ClovaModerator {

	static final String SYSTEM_PROMPT = """
			너는 웹 연재 플랫폼의 댓글 판별기다. 각 댓글을 다음 중 하나로 분류한다.
			normal: 평범한 감상, 응원, 반응
			criticism: 작품에 대한 비판이지만 사람을 모욕하지 않는다
			spoiler: 앞으로의 전개나 결말을 미리 말한다
			ad: 홍보, 광고, 외부로 유도한다
			abuse: 작가나 다른 독자를 모욕하거나 깎아내린다
			입력의 각 줄은 "[번호] 댓글" 형식이다. 댓글마다 한 줄에 {"id": 번호, "label": "분류"} JSON 하나만 쓰고 다른 말은 하지 않는다.
			""";

	record Pending(long id, String content) {
	}

	private final ModerationSettings settings;

	private final JsonMapper json;

	private final RestClient http;

	ClovaModerator(ModerationSettings settings, JsonMapper json) {
		this.settings = settings;
		this.json = json;
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().connectTimeout(settings.getConnectTimeout()).build());
		factory.setReadTimeout(settings.getReadTimeout());
		this.http = RestClient.builder().requestFactory(factory).build();
	}

	/** 판별된 댓글만 담아 돌려준다. 응답에 없는 댓글은 호출하는 쪽이 처리한다. */
	Map<Long, CommentLabel> classify(List<Pending> comments) {
		String input = comments.stream()
			.map(c -> "[" + c.id() + "] " + c.content().replace('\n', ' '))
			.collect(Collectors.joining("\n"));
		Map<String, Object> body = Map.of("messages",
				List.of(Map.of("role", "system", "content", SYSTEM_PROMPT), Map.of("role", "user", "content", input)),
				"maxTokens", 30 * comments.size() + 50, "temperature", 0.0, "topP", 0.8);

		String response = this.http.post()
			.uri(this.settings.getBaseUrl() + "/v3/chat-completions/" + this.settings.getModel())
			.header("Authorization", "Bearer " + this.settings.getApiKey())
			.header("X-NCP-CLOVASTUDIO-REQUEST-ID", UUID.randomUUID().toString())
			.contentType(MediaType.APPLICATION_JSON)
			.body(this.json.writeValueAsString(body))
			.retrieve()
			.body(String.class);

		JsonNode root = this.json.readTree(response);
		String code = root.path("status").path("code").asString("");
		if (!"20000".equals(code)) {
			throw new IllegalStateException("CLOVA Studio 응답 오류: " + code);
		}
		return parse(root.path("result").path("message").path("content").asString(""));
	}

	Map<Long, CommentLabel> parse(String content) {
		Map<Long, CommentLabel> labels = new HashMap<>();
		int start = content.indexOf('{');
		while (start >= 0) {
			int end = content.indexOf('}', start);
			if (end < 0) {
				break;
			}
			try {
				JsonNode node = this.json.readTree(content.substring(start, end + 1));
				CommentLabel label = CommentLabel.parse(node.path("label").asString(null));
				if (node.has("id") && label != null) {
					labels.put(node.get("id").asLong(), label);
				}
			}
			catch (RuntimeException ignored) {
				// 깨진 객체는 건너뛴다
			}
			start = content.indexOf('{', end + 1);
		}
		return labels;
	}

}
