package com.study.serial.catalog;

import com.study.serial.common.worker.WorkerConfig;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
class EpisodePublishScheduler {

	private final EpisodePublisher publisher;

	EpisodePublishScheduler(EpisodePublisher publisher) {
		this.publisher = publisher;
	}

	/** 매분 0초에 돈다. 22:00:00에 공개되는 회차는 그 순간의 실행에서 처리된다. */
	@Scheduled(cron = "${app.publish.cron:0 * * * * *}")
	void run() {
		this.publisher.publishDue();
	}

}
