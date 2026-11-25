package com.study.serial.notification;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.study.serial.common.time.DbTime;
import com.study.serial.common.web.CurrentMember;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class NotificationController {

	record NotificationItem(long id, long episodeId, String type, java.time.Instant createdAt) {
	}

	private final JdbcClient jdbc;

	/** 알림 소비자. 시작과 멈춤을 관리 API로 바꾼다. */
	static final List<String> CONSUMERS = List.of("notification-fanout", "notification-sender");

	private final DlqReplayer replayer;

	private final KafkaListenerEndpointRegistry listeners;

	private final ObjectProvider<RabbitListenerEndpointRegistry> rabbitListeners;

	NotificationController(JdbcClient jdbc, DlqReplayer replayer, KafkaListenerEndpointRegistry listeners,
			ObjectProvider<RabbitListenerEndpointRegistry> rabbitListeners) {
		this.jdbc = jdbc;
		this.replayer = replayer;
		this.listeners = listeners;
		this.rabbitListeners = rabbitListeners;
	}

	/** 알림함. 최신순으로 size개, beforeId보다 오래된 것부터 이어 본다. */
	@GetMapping("/members/me/notifications")
	@Transactional(readOnly = true)
	public List<NotificationItem> notifications(@CurrentMember long memberId,
			@RequestParam(defaultValue = "" + Long.MAX_VALUE) long beforeId,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return this.jdbc.sql("""
				SELECT id, episode_id, type, created_at FROM notification
				WHERE member_id = ? AND id < ? ORDER BY id DESC LIMIT ?
				""")
			.params(memberId, beforeId, size)
			.query((rs, i) -> new NotificationItem(rs.getLong("id"), rs.getLong("episode_id"), rs.getString("type"),
					DbTime.readInstant(rs, "created_at")))
			.list();
	}

	/**
	 * 알림 소비를 멈추거나 다시 시작한다. 핵심 문제를 알림의 간섭 없이 측정할 때와 소비 지연 장애 주입에 쓴다. 멈춘 동안
	 * 메시지는 Kafka에 쌓이고, 다시 시작하면 확정한 오프셋부터 이어 읽는다. 소비자는 worker 인스턴스(app-1)에만 있다.
	 */
	@PostMapping("/admin/notifications/consumers")
	Map<String, Boolean> consumers(@RequestParam boolean running) {
		Map<String, Boolean> state = new LinkedHashMap<>();
		for (String id : CONSUMERS) {
			MessageListenerContainer container = this.listeners.getListenerContainer(id);
			if (running) {
				container.start();
			}
			else {
				container.stop();
			}
			state.put(id, container.isRunning());
		}
		// 발송 구간을 RabbitMQ로 보낼 때(실험 G5)는 그 소비자도 함께 멈추고 시작한다
		this.rabbitListeners.ifAvailable(registry -> {
			var container = registry.getListenerContainer(RabbitNotificationConfig.RabbitNotificationListener.ID);
			if (container != null) {
				if (running) {
					container.start();
				}
				else {
					container.stop();
				}
				state.put(RabbitNotificationConfig.RabbitNotificationListener.ID, container.isRunning());
			}
		});
		return state;
	}

	/** 원인을 고친 뒤 DLQ의 발송 메시지를 되돌린다. 외부에서는 nginx가 /admin을 막는다. */
	@PostMapping("/admin/notifications/dlq/replay")
	Map<String, Integer> replay(@RequestParam(defaultValue = "1000") @Min(1) @Max(100_000) int max) throws Exception {
		return Map.of("replayed", this.replayer.replay(max));
	}

}
