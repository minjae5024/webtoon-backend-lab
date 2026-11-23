package com.study.serial.notification;

import java.time.Duration;
import java.util.Map;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 장애 주입: 가짜 푸시의 지연과 실패를 바꾼다. 알림 소비자는 worker 인스턴스(app-1)에만 있으므로 그 서버에 직접 보낸다.
 * 외부에서는 nginx가 /admin을 막는다.
 */
@RestController
class FakePushController {

	private final FakePushSender sender;

	FakePushController(FakePushSender sender) {
		this.sender = sender;
	}

	/** 값을 주지 않은 항목은 정상(지연 없음, 실패 없음)으로 돌아간다. */
	@PostMapping("/admin/fake-push")
	Map<String, Object> configure(@RequestParam(defaultValue = "0") @Min(0) @Max(60_000) long latencyMs,
			@RequestParam(defaultValue = "false") boolean alwaysFail,
			@RequestParam(defaultValue = "0") @Min(0) int failNext) {
		this.sender.reset();
		this.sender.setLatency(Duration.ofMillis(latencyMs));
		this.sender.setAlwaysFail(alwaysFail);
		this.sender.failNext(failNext);
		return Map.of("latencyMs", latencyMs, "alwaysFail", alwaysFail, "failNext", failNext);
	}

}
