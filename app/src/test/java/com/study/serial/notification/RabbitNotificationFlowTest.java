package com.study.serial.notification;

import java.time.Duration;
import java.time.Instant;
import java.util.stream.LongStream;

import com.study.serial.catalog.EpisodePublisher;
import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 발송 구간을 RabbitMQ로 보낼 때도 Kafka와 같은 규칙(빠짐없이 한 번씩, 계속 실패하면 DLQ)이 지켜지는지 본다(실험 G5).
 * 공개 이벤트의 분배는 그대로 Kafka 소비자가 하고, 분배한 발송 메시지만 RabbitMQ 큐로 간다.
 */
@TestPropertySource(properties = { "app.notification.send-broker=rabbitmq",
		"spring.rabbitmq.listener.simple.retry.initial-interval=50ms" })
@Import(RabbitNotificationFlowTest.Rabbit.class)
class RabbitNotificationFlowTest extends IntegrationTest {

	static final int SUBSCRIBERS = 2500;

	@TestConfiguration(proxyBeanMethods = false)
	static class Rabbit {

		@Bean
		@ServiceConnection
		RabbitMQContainer rabbitContainer() {
			return new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.1"));
		}

	}

	@Autowired
	EpisodePublisher publisher;

	@Autowired
	OutboxRelay relay;

	@Autowired
	KafkaListenerEndpointRegistry kafkaListeners;

	@Autowired
	RabbitListenerEndpointRegistry rabbitListeners;

	@Autowired
	RabbitAdmin rabbitAdmin;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
		new JdbcTemplate(this.dataSource).batchUpdate("INSERT INTO subscription (series_id, member_id) VALUES (1, ?)",
				LongStream.rangeClosed(1, SUBSCRIBERS).mapToObj(id -> new Object[] { id }).toList());
		this.rabbitAdmin.purgeQueue(NotificationMessages.NOTIFICATION_SEND, false);
		this.rabbitAdmin.purgeQueue(RabbitNotificationConfig.DLQ, false);
		this.kafkaListeners.getListenerContainer("notification-fanout").start();
		this.rabbitListeners.getListenerContainer(RabbitNotificationConfig.RabbitNotificationListener.ID).start();
		this.clock.set(Instant.parse("2026-11-27T13:00:00Z"));
	}

	@AfterEach
	void stopListeners() {
		this.kafkaListeners.getListenerContainer("notification-fanout").stop();
		this.rabbitListeners.getListenerContainer(RabbitNotificationConfig.RabbitNotificationListener.ID).stop();
	}

	@Test
	@DisplayName("RabbitMQ로 보내도 공개된 회차의 구독자 모두에게 알림이 한 번씩 적재된다")
	void deliversToEverySubscriberOnce() {
		publishAndRelay();

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(notifications()).isEqualTo(SUBSCRIBERS));
		assertThat(this.jdbc.sql("SELECT COUNT(DISTINCT member_id) FROM notification WHERE episode_id = 3")
			.query(Integer.class)
			.single()).isEqualTo(SUBSCRIBERS);
	}

	@Test
	@DisplayName("계속 실패한 범위는 재시도 뒤 RabbitMQ의 DLQ로 간다")
	void deadLettersAfterRetries() {
		this.fakePush.setAlwaysFail(true);
		try {
			publishAndRelay();

			// 범위 3개가 각각 4번 시도한 뒤 DLQ에 들어간다
			await().atMost(Duration.ofSeconds(30)).until(() -> dlqDepth() == 3);
			assertThat(notifications()).isZero();
		}
		finally {
			this.fakePush.setAlwaysFail(false);
		}
	}

	private long dlqDepth() {
		var info = this.rabbitAdmin.getQueueInfo(RabbitNotificationConfig.DLQ);
		return info == null ? 0 : info.getMessageCount();
	}

	private void publishAndRelay() {
		assertThat(this.publisher.publishDue()).isEqualTo(1);
		assertThat(this.relay.relay()).isEqualTo(1);
	}

	private int notifications() {
		return this.jdbc.sql("SELECT COUNT(*) FROM notification WHERE episode_id = 3").query(Integer.class).single();
	}

}
