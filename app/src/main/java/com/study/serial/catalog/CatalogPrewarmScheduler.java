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

	/**
	 * 10초마다 돈다. 공개 1분 전에 채우려면 확인 간격이 1분보다 충분히 짧아야 한다.
	 * 멱등이라 worker가 여러 대여도 된다(실험 M3처럼).
	 */
	@Scheduled(fixedDelayString = "${app.cache.prewarm-interval-ms:10000}",
			initialDelayString = "${app.cache.prewarm-interval-ms:10000}")
	void run() {
		this.prewarmer.prewarmUpcoming();
	}

}
