package com.study.serial.notification;

import com.study.serial.common.worker.WorkerConfig;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
class OutboxRelayScheduler {

	private final OutboxRelay relay;

	OutboxRelayScheduler(OutboxRelay relay) {
		this.relay = relay;
	}

	@Scheduled(fixedDelayString = "${app.notification.relay-interval:500ms}")
	void run() {
		this.relay.relay();
	}

}
