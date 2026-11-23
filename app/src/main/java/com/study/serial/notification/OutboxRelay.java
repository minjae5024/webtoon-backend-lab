package com.study.serial.notification;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 아웃박스에 쌓인 이벤트를 Kafka로 내보낸다.
 *
 * 한 트랜잭션에서 아직 안 보낸 행을 잠그고(FOR UPDATE SKIP LOCKED, 릴레이가 여럿이어도 겹치지 않는다),
 * 보내기가 모두 확인되면 published_at을 채워 확정한다. 보낸 뒤 확정 전에 죽으면 다시 보낸다.
 * 그래서 이 단계의 전달은 "적어도 한 번"이고, 중복은 소비하는 쪽이 걸러낸다.
 */
@Component
public class OutboxRelay {

	static final Map<String, String> TOPICS = Map.of("EPISODE_PUBLISHED", NotificationMessages.EPISODE_PUBLISHED);

	record Event(long id, String type, long aggregateId, String payload) {
	}

	private final JdbcClient jdbc;

	private final KafkaTemplate<String, String> kafka;

	private final TransactionTemplate tx;

	private final NotificationSettings settings;

	private final Clock clock;

	private final Counter relayed;

	OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
			NotificationSettings settings, Clock clock, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.kafka = kafka;
		this.tx = tx;
		this.settings = settings;
		this.clock = clock;
		this.relayed = Counter.builder("outbox.relayed").register(registry);
	}

	/** 내보낸 이벤트 수를 돌려준다. */
	public int relay() {
		Integer count = this.tx.execute(status -> {
			List<Event> events = this.jdbc.sql("""
					SELECT id, event_type, aggregate_id, payload FROM outbox_event
					WHERE published_at IS NULL ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED
					""")
				.param(this.settings.getRelayBatchSize())
				.query((rs, i) -> new Event(rs.getLong("id"), rs.getString("event_type"), rs.getLong("aggregate_id"),
						rs.getString("payload")))
				.list();
			if (events.isEmpty()) {
				return 0;
			}
			List<CompletableFuture<?>> sends = new ArrayList<>();
			for (Event event : events) {
				String topic = TOPICS.get(event.type());
				if (topic == null) {
					throw new IllegalStateException("모르는 이벤트 종류: " + event.type());
				}
				// 같은 회차의 이벤트는 같은 파티션으로 가 순서가 지켜진다
				sends.add(this.kafka.send(topic, String.valueOf(event.aggregateId()), event.payload()));
			}
			try {
				CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
			}
			catch (Exception e) {
				throw new IllegalStateException("Kafka 전송 실패. 다음 실행에서 다시 보낸다", e);
			}
			LocalDateTime now = LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
			this.jdbc.sql("UPDATE outbox_event SET published_at = :now WHERE id IN (:ids)")
				.param("now", now)
				.param("ids", events.stream().map(Event::id).toList())
				.update();
			return events.size();
		});
		this.relayed.increment(count);
		return count;
	}

}
