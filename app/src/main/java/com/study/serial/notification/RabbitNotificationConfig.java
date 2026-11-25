package com.study.serial.notification;

import java.util.concurrent.CompletableFuture;

import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 발송 구간을 RabbitMQ로 보낼 때의 큐, 보내는 쪽, 받는 쪽. (실험 G5, app.notification.send-broker=rabbitmq)
 *
 * Kafka 쪽과 같은 규칙을 지킨다.
 * - 브로커가 받았다고 확인해야 보낸 것으로 본다(Kafka acks=all ↔ 발행 확인 publisher confirm).
 * - 실패하면 같은 소비자 안에서 3번 더 시도하고, 그래도 실패하면 DLQ로 보낸다(application.yml의 retry 설정과
 *   default-requeue-rejected=false, 큐의 dead-letter 설정).
 * - 중복 처리는 소비자가 알림 유니크 제약으로 걸러낸다(NotificationSender).
 * 다른 점: Kafka는 읽은 뒤에도 메시지가 남고 오프셋으로 다시 읽을 수 있다. RabbitMQ는 확인(ack)하면 지운다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.notification.send-broker", havingValue = "rabbitmq")
class RabbitNotificationConfig {

	static final String DLQ = NotificationMessages.NOTIFICATION_SEND + NotificationMessages.DLQ_SUFFIX;

	/** 쿼럼 큐는 디스크에 쓰고(복제본이 있으면 과반이 기록한 뒤) 확인한다. 브로커가 재시작해도 남는다. */
	@Bean
	Queue notificationSendRabbitQueue() {
		return QueueBuilder.durable(NotificationMessages.NOTIFICATION_SEND)
			.quorum()
			.deadLetterExchange("")
			.deadLetterRoutingKey(DLQ)
			.build();
	}

	@Bean
	Queue notificationSendRabbitDlq() {
		return QueueBuilder.durable(DLQ).quorum().build();
	}

	@Bean
	NotificationSendQueue rabbitSendQueue(RabbitTemplate rabbit) {
		return (key, payload) -> {
			CorrelationData correlation = new CorrelationData(key);
			rabbit.convertAndSend("", NotificationMessages.NOTIFICATION_SEND, payload, correlation);
			return correlation.getFuture().thenCompose(confirm -> confirm.ack() ? CompletableFuture.completedFuture(confirm)
					: CompletableFuture.failedFuture(new IllegalStateException("RabbitMQ가 발행을 거절했다: " + confirm.reason())));
		};
	}

	@Bean
	RabbitNotificationListener rabbitNotificationListener(NotificationSender sender) {
		return new RabbitNotificationListener(sender);
	}

	static class RabbitNotificationListener {

		static final String ID = "notification-sender-rabbit";

		private final NotificationSender sender;

		RabbitNotificationListener(NotificationSender sender) {
			this.sender = sender;
		}

		@RabbitListener(id = ID, queues = NotificationMessages.NOTIFICATION_SEND,
				concurrency = "${app.notification.sender-concurrency:3}",
				autoStartup = "${app.notification.consume:${app.worker.enabled:true}}")
		void onBatch(String payload) {
			this.sender.deliver(payload);
		}

	}

}
