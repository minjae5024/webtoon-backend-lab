package com.study.serial.notification;

import java.util.concurrent.CompletableFuture;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** 발송 메시지를 Kafka 토픽(notification.send)으로 보낸다. 키가 같은 범위는 같은 파티션으로 간다. 기본값이다. */
@Component
@ConditionalOnProperty(name = "app.notification.send-broker", havingValue = "kafka", matchIfMissing = true)
class KafkaNotificationSendQueue implements NotificationSendQueue {

	private final KafkaTemplate<String, String> kafka;

	KafkaNotificationSendQueue(KafkaTemplate<String, String> kafka) {
		this.kafka = kafka;
	}

	@Override
	public CompletableFuture<?> send(String key, String payload) {
		return this.kafka.send(NotificationMessages.NOTIFICATION_SEND, key, payload);
	}

}
