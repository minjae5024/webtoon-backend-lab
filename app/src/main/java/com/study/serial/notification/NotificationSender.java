package com.study.serial.notification;

import java.util.ArrayList;
import java.util.List;

import com.study.serial.notification.NotificationMessages.NotificationBatch;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구독자 범위 하나에 알림을 적재하고 푸시를 보낸다.
 *
 * - 알림함: notification의 UNIQUE(member_id, episode_id, type)로 회원마다 정확히 한 번 들어간다.
 * - 푸시: 새로 적재된 회원에게만 보낸다. 적재와 푸시가 한 트랜잭션이라, 푸시가 실패하면 적재도 취소되고 메시지가
 *   다시 처리된다. 실패 직전까지 보낸 푸시는 다시 갈 수 있어 푸시는 "적어도 한 번"이다.
 */
@Component
class NotificationSender {

	static final String TYPE = "NEW_EPISODE";

	private final JdbcClient jdbc;

	private final JdbcTemplate jdbcTemplate;

	private final JsonMapper json;

	private final FakePushSender push;

	private final TransactionTemplate tx;

	private final TransactionTemplate readOnly;

	private final MeterRegistry registry;

	NotificationSender(JdbcClient jdbc, JdbcTemplate jdbcTemplate, JsonMapper json, FakePushSender push,
			PlatformTransactionManager transactionManager, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.jdbcTemplate = jdbcTemplate;
		this.json = json;
		this.push = push;
		this.tx = new TransactionTemplate(transactionManager);
		this.readOnly = new TransactionTemplate(transactionManager);
		this.readOnly.setReadOnly(true);
		this.registry = registry;
	}

	@KafkaListener(id = "notification-sender", topics = NotificationMessages.NOTIFICATION_SEND,
			groupId = "notification-sender", concurrency = "${app.notification.sender-concurrency:3}",
			autoStartup = "${app.notification.consume:${app.worker.enabled:true}}")
	void onBatch(String payload) {
		deliver(payload);
	}

	/** 범위 하나의 구독자에게 알림을 적재하고 푸시한다. Kafka와 RabbitMQ 소비자가 함께 쓴다. */
	void deliver(String payload) {
		NotificationBatch batch = this.json.readValue(payload, NotificationBatch.class);
		List<Long> members = this.readOnly.execute(status -> this.jdbc.sql("""
				SELECT member_id FROM subscription
				WHERE series_id = ? AND member_id > ? AND member_id <= ? ORDER BY member_id
				""").params(batch.seriesId(), batch.afterMemberId(), batch.toMemberId()).query(Long.class).list());

		int delivered = this.tx.execute(status -> {
			int[] inserted = this.jdbcTemplate.batchUpdate(
					"INSERT IGNORE INTO notification (member_id, episode_id, type) VALUES (?, ?, '" + TYPE + "')",
					members.stream().map(m -> new Object[] { m, batch.episodeId() }).toList());
			List<Long> fresh = new ArrayList<>();
			for (int i = 0; i < inserted.length; i++) {
				if (inserted[i] == 1) {
					fresh.add(members.get(i));
				}
			}
			if (!fresh.isEmpty()) {
				this.push.send(batch.episodeId(), fresh);
			}
			return fresh.size();
		});
		this.registry.counter("notification.delivered").increment(delivered);
		this.registry.counter("notification.duplicate.skipped").increment(members.size() - delivered);
	}

}
