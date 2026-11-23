package com.study.serial.notification;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Component;

/**
 * 실제 푸시 대신 쓰는 가짜 발송기. 지연과 실패를 조절해 재시도, DLQ, 소비 지연을 재현한다.
 */
@Component
public class FakePushSender {

	private final MeterRegistry registry;

	private volatile Duration latency = Duration.ZERO;

	private volatile boolean alwaysFail;

	private final AtomicInteger failNext = new AtomicInteger();

	FakePushSender(MeterRegistry registry) {
		this.registry = registry;
	}

	void send(long episodeId, List<Long> memberIds) {
		if (!this.latency.isZero()) {
			try {
				Thread.sleep(this.latency);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if (this.alwaysFail || this.failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
			this.registry.counter("notification.push", "result", "failed").increment();
			throw new PushFailedException("푸시 발송 실패 (가짜)");
		}
		this.registry.counter("notification.push", "result", "sent").increment(memberIds.size());
	}

	public void setLatency(Duration latency) {
		this.latency = latency;
	}

	public void setAlwaysFail(boolean alwaysFail) {
		this.alwaysFail = alwaysFail;
	}

	/** 다음 n번의 호출을 실패시킨다. */
	public void failNext(int n) {
		this.failNext.set(n);
	}

	public void reset() {
		this.latency = Duration.ZERO;
		this.alwaysFail = false;
		this.failNext.set(0);
	}

	static class PushFailedException extends RuntimeException {

		PushFailedException(String message) {
			super(message);
		}

	}

}
