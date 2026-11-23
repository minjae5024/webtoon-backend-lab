package com.study.serial.notification;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.study.serial.notification.NotificationMessages.EpisodePublished;
import com.study.serial.notification.NotificationMessages.NotificationBatch;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회차 공개 이벤트 하나를 구독자 범위 단위의 발송 메시지 여러 개로 나눈다.
 *
 * 구독자 수십만 명을 메시지 하나로 처리하면 실패했을 때 전부를 다시 해야 하고, 한 소비자가 오래 붙잡는다.
 * 회원 번호 순으로 batchSize명씩 끊어, 실패하면 그 범위만 다시 처리하고 여러 소비자가 나눠 처리하게 한다.
 * 같은 이벤트를 두 번 받으면 같은 범위가 두 번 나가지만, 발송 쪽이 알림 유니크 제약으로 걸러낸다.
 */
@Component
class NotificationFanout {

	private final JdbcClient jdbc;

	private final KafkaTemplate<String, String> kafka;

	private final JsonMapper json;

	private final NotificationSettings settings;

	private final TransactionTemplate readOnly;

	private final MeterRegistry registry;

	NotificationFanout(JdbcClient jdbc, KafkaTemplate<String, String> kafka, JsonMapper json,
			NotificationSettings settings, PlatformTransactionManager transactionManager, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.kafka = kafka;
		this.json = json;
		this.settings = settings;
		this.readOnly = new TransactionTemplate(transactionManager);
		this.readOnly.setReadOnly(true);
		this.registry = registry;
	}

	@KafkaListener(id = "notification-fanout", topics = NotificationMessages.EPISODE_PUBLISHED,
			groupId = "notification-fanout", autoStartup = "${app.notification.consume:${app.worker.enabled:true}}")
	void onEpisodePublished(String payload) throws Exception {
		EpisodePublished event = this.json.readValue(payload, EpisodePublished.class);
		List<CompletableFuture<?>> sends = new ArrayList<>();
		long after = 0;
		while (true) {
			// 구독 표의 기본 키(series_id, member_id)를 따라 읽는다. 복제본에서 읽어 원본의 부담을 던다.
			long from = after;
			List<Long> page = this.readOnly.execute(status -> this.jdbc.sql("""
					SELECT member_id FROM subscription WHERE series_id = ? AND member_id > ?
					ORDER BY member_id LIMIT ?
					""").params(event.seriesId(), from, this.settings.getBatchSize()).query(Long.class).list());
			if (page.isEmpty()) {
				break;
			}
			long to = page.get(page.size() - 1);
			NotificationBatch batch = new NotificationBatch(event.episodeId(), event.seriesId(), after, to);
			sends.add(this.kafka.send(NotificationMessages.NOTIFICATION_SEND, event.episodeId() + ":" + after,
					this.json.writeValueAsString(batch)));
			after = to;
		}
		// 모두 보내졌는지 확인한 뒤에 반환해야 오프셋이 확정된다
		CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
		this.registry.counter("notification.fanout.batches").increment(sends.size());
	}

}
