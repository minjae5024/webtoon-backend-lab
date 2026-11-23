package com.study.serial.notification;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import tools.jackson.core.JacksonException;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

/**
 * 토픽과 소비 실패 처리.
 *
 * 소비가 실패하면 같은 소비자 스레드에서 간격을 늘려 가며 다시 시도하고(그동안 그 파티션은 멈춘다),
 * 횟수를 넘기면 원래 토픽 이름에 .dlq를 붙인 토픽으로 보낸다. 메시지 형식이 깨진 경우는 다시 해도 같으므로 바로 보낸다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationSettings.class)
class KafkaConfig {

	@Bean
	NewTopic episodePublishedTopic() {
		return TopicBuilder.name(NotificationMessages.EPISODE_PUBLISHED).partitions(3).replicas(1).build();
	}

	@Bean
	NewTopic notificationSendTopic() {
		return TopicBuilder.name(NotificationMessages.NOTIFICATION_SEND).partitions(6).replicas(1).build();
	}

	@Bean
	NewTopic episodePublishedDlq() {
		return TopicBuilder.name(NotificationMessages.EPISODE_PUBLISHED + NotificationMessages.DLQ_SUFFIX)
			.partitions(1)
			.replicas(1)
			.build();
	}

	@Bean
	NewTopic notificationSendDlq() {
		return TopicBuilder.name(NotificationMessages.NOTIFICATION_SEND + NotificationMessages.DLQ_SUFFIX)
			.partitions(1)
			.replicas(1)
			.build();
	}

	@Bean
	DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, NotificationSettings settings) {
		// 파티션을 -1로 두면 DLQ 토픽의 파티션은 프로듀서가 고른다. 원래 토픽과 파티션 수가 달라도 된다.
		DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(template,
				(record, exception) -> new TopicPartition(record.topic() + NotificationMessages.DLQ_SUFFIX, -1));
		ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(settings.getRetryMaxAttempts());
		backOff.setInitialInterval(settings.getRetryInitialInterval().toMillis());
		backOff.setMultiplier(2.0);
		DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
		handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class);
		return handler;
	}

}
