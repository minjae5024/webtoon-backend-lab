package com.study.serial.notification;

import java.util.List;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FakePushControllerTest {

	private final FakePushSender sender = new FakePushSender(new SimpleMeterRegistry());

	private final MockMvcTester mvc = MockMvcTester
		.create(MockMvcBuilders.standaloneSetup(new FakePushController(this.sender)).build());

	@Test
	@DisplayName("지연과 다음 실패 횟수를 바꾸고, 값을 주지 않으면 정상으로 돌아간다")
	void configuresLatencyAndFailures() {
		assertThat(this.mvc.post().uri("/admin/fake-push?latencyMs=30&failNext=1")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.latencyMs")
			.isEqualTo(30);

		long started = System.nanoTime();
		assertThatThrownBy(() -> this.sender.send(1L, List.of(1L))).isInstanceOf(FakePushSender.PushFailedException.class);
		assertThat((System.nanoTime() - started) / 1_000_000).isGreaterThanOrEqualTo(30);
		this.sender.send(1L, List.of(1L));

		assertThat(this.mvc.post().uri("/admin/fake-push?alwaysFail=true")).hasStatusOk();
		assertThatThrownBy(() -> this.sender.send(1L, List.of(1L))).isInstanceOf(FakePushSender.PushFailedException.class);

		assertThat(this.mvc.post().uri("/admin/fake-push")).hasStatusOk();
		this.sender.send(1L, List.of(1L));
	}

}
