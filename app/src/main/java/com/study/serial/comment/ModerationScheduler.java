package com.study.serial.comment;

import com.study.serial.common.worker.WorkerConfig;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
class ModerationScheduler {

	private final ModerationWorker worker;

	ModerationScheduler(ModerationWorker worker) {
		this.worker = worker;
	}

	@Scheduled(fixedDelayString = "${app.moderation.interval:1s}")
	void run() {
		this.worker.moderatePending();
	}

}
