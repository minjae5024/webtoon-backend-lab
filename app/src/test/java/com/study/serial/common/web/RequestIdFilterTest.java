package com.study.serial.common.web;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

	private final MockMvcTester mvc = MockMvcTester.create(MockMvcBuilders.standaloneSetup(new Probe())
		.setControllerAdvice(new ApiExceptionHandler())
		.addFilters(new RequestIdFilter())
		.build());

	@Test
	@DisplayName("nginx가 넘긴 요청 식별자를 로그와 응답 헤더에 그대로 쓴다")
	void keepsIncomingRequestId() {
		assertThat(this.mvc.get().uri("/probe/mdc").header(RequestIdFilter.HEADER, "a1b2-c3_d4")).hasStatusOk()
			.hasHeader(RequestIdFilter.HEADER, "a1b2-c3_d4")
			.hasBodyTextEqualTo("a1b2-c3_d4");
		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).as("요청이 끝나면 MDC에서 지운다").isNull();
	}

	@Test
	@DisplayName("헤더가 없거나 로그를 깨뜨릴 수 있는 값이면 새 식별자를 만든다")
	void replacesMissingOrUnsafeRequestId() {
		for (String header : new String[] { null, "", "has space", "line\nbreak", "x".repeat(65) }) {
			var request = this.mvc.get().uri("/probe/mdc");
			if (header != null) {
				request.header(RequestIdFilter.HEADER, header);
			}
			var result = request.exchange();
			String id = result.getResponse().getHeader(RequestIdFilter.HEADER);
			assertThat(id).as("헤더 값: %s", header).matches("[0-9a-f-]{36}");
			assertThat(result).hasBodyTextEqualTo(id);
		}
	}

	@Test
	@DisplayName("처리하지 못한 예외는 500 문제 응답으로 바꾸고 요청 식별자를 함께 돌려준다")
	void unexpectedExceptionBecomesProblem() {
		assertThat(this.mvc.get().uri("/probe/fail").header(RequestIdFilter.HEADER, "req-500"))
			.hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
			.hasHeader(RequestIdFilter.HEADER, "req-500")
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("INTERNAL_ERROR");
	}

	@Test
	@DisplayName("Spring MVC의 표준 예외는 원래 상태 코드를 유지한다")
	void frameworkExceptionsKeepTheirStatus() {
		assertThat(this.mvc.post().uri("/probe/mdc")).hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
		assertThat(this.mvc.get().uri("/probe/none")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(this.mvc.post().uri("/probe/echo").contentType(MediaType.APPLICATION_JSON).content("{broken"))
			.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(this.mvc.post().uri("/probe/echo").contentType(MediaType.TEXT_PLAIN).content("x"))
			.hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
	}

	@RestController
	static class Probe {

		@GetMapping("/probe/mdc")
		String mdc() {
			return MDC.get(RequestIdFilter.MDC_KEY);
		}

		@GetMapping("/probe/fail")
		String fail() {
			throw new IllegalStateException("예상하지 못한 실패");
		}

		@PostMapping("/probe/echo")
		Map<String, Object> echo(@RequestBody Map<String, Object> body) {
			return body;
		}

	}

}
