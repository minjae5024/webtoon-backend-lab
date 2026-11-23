package com.study.serial.engagement;

import java.time.Clock;
import java.time.LocalDate;

import com.study.serial.common.time.TimeConfig;
import com.study.serial.common.worker.WorkerConfig;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
class EngagementSchedulers {

	private final ViewBucketFlusher views;

	private final LikeCountReconciler likes;

	private final Clock clock;

	EngagementSchedulers(ViewBucketFlusher views, LikeCountReconciler likes, Clock clock) {
		this.views = views;
		this.likes = likes;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.views.flush-interval:10s}")
	void flushViewBuckets() {
		this.views.flushClosedBuckets();
	}

	@Scheduled(cron = "${app.likes.reconcile-cron:0 0 4 * * *}", zone = "Asia/Seoul")
	void reconcileLikes() throws Exception {
		this.likes.reconcile(LocalDate.now(this.clock.withZone(TimeConfig.SERVICE_ZONE)));
	}

}
