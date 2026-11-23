package com.study.serial.common.outbox;

import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 트랜잭션 아웃박스. 상태 변경과 같은 트랜잭션에서 이벤트를 기록한다.
 * 기록된 이벤트를 Kafka로 내보내는 일은 릴레이가 따로 한다. (docs/design.md 7.1)
 */
@Component
public class OutboxWriter {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	OutboxWriter(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void append(String eventType, long aggregateId, Map<String, ?> payload) {
		this.jdbc.sql("INSERT INTO outbox_event (event_type, aggregate_id, payload) VALUES (?, ?, ?)")
			.params(eventType, aggregateId, this.json.writeValueAsString(payload))
			.update();
	}

}
