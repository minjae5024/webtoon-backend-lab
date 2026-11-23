package com.study.serial.notification;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;

import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * DLQ에 쌓인 발송 메시지를 원래 토픽으로 되돌린다. 원인을 고친 뒤 관리자가 실행한다.
 * 되돌린 메시지가 다시 실패하면 다시 DLQ로 간다.
 */
@Component
class DlqReplayer {

	static final String DLQ = NotificationMessages.NOTIFICATION_SEND + NotificationMessages.DLQ_SUFFIX;

	private final ConsumerFactory<String, String> consumers;

	private final KafkaTemplate<String, String> kafka;

	DlqReplayer(ConsumerFactory<String, String> consumers, KafkaTemplate<String, String> kafka) {
		this.consumers = consumers;
		this.kafka = kafka;
	}

	/** 최대 max건을 되돌리고 되돌린 수를 돌려준다. */
	int replay(int max) throws Exception {
		int replayed = 0;
		try (Consumer<String, String> consumer = this.consumers.createConsumer("notification-dlq-replayer", null)) {
			consumer.subscribe(List.of(DLQ));
			int emptyPolls = 0;
			while (replayed < max && emptyPolls < 3) {
				ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(1));
				if (records.isEmpty()) {
					emptyPolls++;
					continue;
				}
				for (ConsumerRecord<String, String> record : records) {
					this.kafka.send(NotificationMessages.NOTIFICATION_SEND, record.key(), record.value())
						.get(10, TimeUnit.SECONDS);
					replayed++;
				}
				// 되돌린 뒤에 오프셋을 확정한다. 그 사이 죽으면 다시 되돌리지만 발송 쪽이 중복을 걸러낸다.
				consumer.commitSync();
			}
		}
		return replayed;
	}

}
