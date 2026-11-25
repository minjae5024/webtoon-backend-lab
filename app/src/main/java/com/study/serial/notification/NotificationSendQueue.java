package com.study.serial.notification;

import java.util.concurrent.CompletableFuture;

/**
 * 분배한 발송 메시지(NotificationBatch의 JSON)를 소비자에게 실어 나른다. 브로커가 받았다고 확인하면 완료된다.
 * Kafka와 RabbitMQ 구현이 있고 app.notification.send-broker로 고른다(실험 G5).
 */
interface NotificationSendQueue {

	CompletableFuture<?> send(String key, String payload);

}
