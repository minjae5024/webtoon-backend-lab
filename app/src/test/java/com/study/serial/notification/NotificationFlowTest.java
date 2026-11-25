package com.study.serial.notification;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;

import com.study.serial.catalog.EpisodePublisher;
import com.study.serial.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.ConsumerFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 회차 공개부터 알림 적재까지 실제 MySQL과 Kafka로 확인한다.
 * 기본 데이터에서 작품 1의 3화(id 3)가 13:00 UTC에 공개된다. 다른 테스트에서 남은 메시지가 섞이지 않도록 회차 번호로 거른다.
 */
class NotificationFlowTest extends IntegrationTest {

	static final int SUBSCRIBERS = 2500;

	@Autowired
	EpisodePublisher publisher;

	@Autowired
	OutboxRelay relay;

	@Autowired
	DlqReplayer replayer;

	@Autowired
	KafkaListenerEndpointRegistry listeners;

	@Autowired
	MeterRegistry registry;

	@Autowired
	ConsumerFactory<String, String> consumers;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
		new JdbcTemplate(this.dataSource).batchUpdate("INSERT INTO subscription (series_id, member_id) VALUES (1, ?)",
				LongStream.rangeClosed(1, SUBSCRIBERS).mapToObj(id -> new Object[] { id }).toList());
		// 테스트 기반은 worker를 꺼 두므로 소비자를 직접 켠다
		this.listeners.getListenerContainer("notification-fanout").start();
		this.listeners.getListenerContainer("notification-sender").start();
		this.clock.set(Instant.parse("2026-11-27T13:00:00Z"));
	}

	@AfterEach
	void stopListeners() {
		this.listeners.getListenerContainer("notification-fanout").stop();
		this.listeners.getListenerContainer("notification-sender").stop();
	}

	@Test
	@DisplayName("공개된 회차의 구독자 모두에게 알림이 한 번씩 적재된다")
	void deliversToEverySubscriberOnce() {
		double batches = counter("notification.fanout.batches");

		publishAndRelay();

		awaitNotifications(SUBSCRIBERS);
		assertThat(this.jdbc.sql("SELECT COUNT(DISTINCT member_id) FROM notification WHERE episode_id = 3")
			.query(Integer.class)
			.single()).isEqualTo(SUBSCRIBERS);
		assertThat(counter("notification.fanout.batches") - batches).isEqualTo(3);
		assertThat(this.jdbc.sql("SELECT published_at IS NOT NULL FROM outbox_event").query(Boolean.class).single())
			.isTrue();
		assertThat(this.mvc.get().uri("/members/me/notifications").header("X-Member-Id", "1")).bodyJson()
			.extractingPath("$[0].episodeId")
			.isEqualTo(3);
	}

	@Test
	@DisplayName("릴레이가 같은 이벤트를 두 번 보내도 알림은 늘지 않는다")
	void duplicateEventDoesNotDuplicateNotifications() {
		publishAndRelay();
		awaitNotifications(SUBSCRIBERS);
		double skipped = counter("notification.duplicate.skipped");

		// 보낸 뒤 확정 전에 죽은 상황: 아직 안 보낸 것으로 남아 다시 보낸다
		this.jdbc.sql("UPDATE outbox_event SET published_at = NULL").update();
		assertThat(this.relay.relay()).isEqualTo(1);

		await().atMost(Duration.ofSeconds(30))
			.untilAsserted(() -> assertThat(counter("notification.duplicate.skipped") - skipped).isEqualTo(SUBSCRIBERS));
		assertThat(notifications()).isEqualTo(SUBSCRIBERS);
	}

	@Test
	@DisplayName("소비를 멈춘 동안 알림은 쌓이기만 하고, 다시 시작하면 빠짐없이 적재된다")
	void pausedConsumersCatchUpAfterResume() {
		// 그룹 참여가 끝나기 전에 멈추면 재조정이 끝나지 않아, 다시 시작한 소비자가 한참 동안 파티션을 배정받지 못했다
		awaitAssignment();
		assertThat(this.mvc.post().uri("/admin/notifications/consumers?running=false")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.notification-fanout")
			.isEqualTo(false);

		publishAndRelay();

		await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5)).until(() -> notifications() == 0);

		assertThat(this.mvc.post().uri("/admin/notifications/consumers?running=true")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.notification-sender")
			.isEqualTo(true);
		awaitNotifications(SUBSCRIBERS);
	}

	@Test
	@DisplayName("일시적인 푸시 실패는 다시 시도해 결국 모두 적재된다")
	void retriesTransientFailure() {
		this.fakePush.failNext(2);

		publishAndRelay();

		awaitNotifications(SUBSCRIBERS);
	}

	@Test
	@DisplayName("계속 실패한 범위는 DLQ로 가고, 원인을 고친 뒤 되돌리면 적재된다")
	void deadLettersAndReplays() throws Exception {
		// 소비자가 그룹에 들어오는 중에 보내면 재조정이 끼어, 넘겨받은 소비자가 재시도 횟수를 처음부터 다시 센다
		awaitAssignment();
		this.fakePush.setAlwaysFail(true);
		double failed = counter("notification.push", "result", "failed");
		long dlqBefore = dlqEndOffset();

		publishAndRelay();

		// 실패 횟수가 아니라 DLQ에 들어간 메시지 수로 기다린다. 실패 횟수만 보면 마지막 범위가 DLQ에 가기 전에
		// 되돌리기로 넘어갈 수 있다(2026-11-25 CI에서 되돌린 수가 3이 아니라 2였다).
		await().atMost(Duration.ofSeconds(30)).until(() -> dlqEndOffset() - dlqBefore == 3);
		// 범위 3개 × (첫 시도 1 + 재시도 3). 그래도 재조정이 끼면 더 많을 수 있다.
		assertThat(counter("notification.push", "result", "failed") - failed).isGreaterThanOrEqualTo(12);
		assertThat(notifications()).isZero();

		this.fakePush.setAlwaysFail(false);
		assertThat(this.replayer.replay(100)).isEqualTo(3);

		awaitNotifications(SUBSCRIBERS);
	}

	private void awaitAssignment() {
		await().atMost(Duration.ofSeconds(30))
			.until(() -> NotificationController.CONSUMERS.stream()
				.map(this.listeners::getListenerContainer)
				.allMatch(c -> c.getAssignedPartitions() != null && !c.getAssignedPartitions().isEmpty()));
	}

	private long dlqEndOffset() {
		TopicPartition dlq = new TopicPartition(DlqReplayer.DLQ, 0);
		try (Consumer<String, String> consumer = this.consumers.createConsumer("notification-dlq-probe", null)) {
			return consumer.endOffsets(List.of(dlq)).getOrDefault(dlq, 0L);
		}
	}

	private void publishAndRelay() {
		assertThat(this.publisher.publishDue()).isEqualTo(1);
		assertThat(this.relay.relay()).isEqualTo(1);
	}

	private void awaitNotifications(int expected) {
		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(notifications()).isEqualTo(expected));
	}

	private int notifications() {
		return this.jdbc.sql("SELECT COUNT(*) FROM notification WHERE episode_id = 3").query(Integer.class).single();
	}

	private double counter(String name, String... tags) {
		var counter = this.registry.find(name).tags(tags).counter();
		return counter == null ? 0 : counter.count();
	}

}
