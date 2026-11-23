package com.study.serial.catalog;

import com.study.serial.common.worker.WorkerConfig;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
class CatalogPrewarmScheduler {

	private final CatalogPrewarmer prewarmer;

	CatalogPrewarmScheduler(CatalogPrewarmer prewarmer) {
		this.prewarmer = prewarmer;
	}

	/** 매시 59분 0초. 정각까지 60초 안에 다음 구간을 채운다. */
	@Scheduled(cron = "${app.cache.prewarm-cron:0 59 * * * *}")
	void run() {
		this.prewarmer.prewarmNextWindow();
	}

}
