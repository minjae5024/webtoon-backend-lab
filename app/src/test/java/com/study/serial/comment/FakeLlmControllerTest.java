package com.study.serial.comment;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class FakeLlmControllerTest {

	final JsonMapper json = JsonMapper.builder().build();

	@Test
	@DisplayName("가짜 서버는 CLOVA Studio 응답 형식으로 줄마다 분류를 돌려준다")
	@SuppressWarnings("unchecked")
	void respondsInClovaShape() throws Exception {
		FakeLlmController fake = new FakeLlmController(this.json);
		String request = this.json.writeValueAsString(Map.of("messages",
				java.util.List.of(Map.of("role", "system", "content", "규칙"),
						Map.of("role", "user", "content", "[1] 잘 봤어요\n[2] 부업 링크 드림\n[3] 작가 수준 바닥"))));

		Map<String, Object> body = fake.chat("HCX-DASH-002", request).getBody();

		Map<String, Object> message = (Map<String, Object>) ((Map<String, Object>) body.get("result")).get("message");
		ClovaModerator moderator = new ClovaModerator(new ModerationSettings(), this.json);
		assertThat(moderator.parse((String) message.get("content"))).containsEntry(1L, CommentLabel.NORMAL)
			.containsEntry(2L, CommentLabel.AD)
			.containsEntry(3L, CommentLabel.ABUSE);
	}

	@Test
	@DisplayName("실패율을 1로 두면 503을 준다")
	void failsOnDemand() throws Exception {
		FakeLlmController fake = new FakeLlmController(this.json);
		fake.configure(0, 1.0);

		assertThat(fake.chat("m", "{\"messages\":[{\"content\":\"[1] a\"}]}").getStatusCode().value()).isEqualTo(503);
	}

	@Test
	@DisplayName("모델이 객체를 여러 줄에 걸쳐 쓰거나 모르는 분류를 줘도 읽을 수 있는 것만 읽는다")
	void parsesLooseOutput() {
		ClovaModerator moderator = new ClovaModerator(new ModerationSettings(), this.json);

		assertThat(moderator.parse("```json\n{\n \"id\": 5,\n \"label\": \"spoiler\"\n}\n{\"id\": 6, \"label\": \"weird\"}```"))
			.containsOnlyKeys(5L)
			.containsEntry(5L, CommentLabel.SPOILER);
	}

}
