package com.study.serial.catalog;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.study.serial.common.outbox.OutboxWriter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공개 시각이 지난 SCHEDULED 회차를 PUBLISHED로 바꾸고, 같은 트랜잭션에 공개 이벤트를 기록한다.
 *
 * 사용자에게 보이는지는 이 작업과 관계없이 publish_at으로 판정한다. 이 작업은 알림 같은 후속 처리의 시작점이다.
 * 조건부 갱신(status = 'SCHEDULED')이라 작업이 두 번 돌거나 여러 인스턴스가 동시에 돌아도 이벤트는 한 번만 남는다.
 */
@Component
public class EpisodePublisher {

	public static final String EVENT_TYPE = "EPISODE_PUBLISHED";

	static final int BATCH_SIZE = 1000;

	private static final Logger log = LoggerFactory.getLogger(EpisodePublisher.class);

	private final JdbcClient jdbc;

	private final OutboxWriter outbox;

	private final TransactionTemplate tx;

	private final Clock clock;

	private final Counter published;

	EpisodePublisher(JdbcClient jdbc, OutboxWriter outbox, TransactionTemplate tx, Clock clock,
			MeterRegistry registry) {
		this.jdbc = jdbc;
		this.outbox = outbox;
		this.tx = tx;
		this.clock = clock;
		this.published = Counter.builder("episode.published").register(registry);
	}

	record Due(long id, long seriesId, LocalDateTime publishAt) {
	}

	public int publishDue() {
		LocalDateTime now = LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
		List<Due> due = this.jdbc.sql("""
				SELECT id, series_id, publish_at FROM episode
				WHERE status = 'SCHEDULED' AND publish_at <= ?
				ORDER BY publish_at, id
				LIMIT ?
				""")
			.params(now, BATCH_SIZE)
			.query((rs, i) -> new Due(rs.getLong("id"), rs.getLong("series_id"),
					rs.getTimestamp("publish_at").toLocalDateTime()))
			.list();

		int count = 0;
		for (Due episode : due) {
			if (Boolean.TRUE.equals(this.tx.execute(status -> publish(episode)))) {
				count++;
			}
		}
		if (count > 0) {
			this.published.increment(count);
			log.info("published {} episodes", count);
		}
		return count;
	}

	private boolean publish(Due episode) {
		int changed = this.jdbc.sql("UPDATE episode SET status = 'PUBLISHED' WHERE id = ? AND status = 'SCHEDULED'")
			.param(episode.id())
			.update();
		if (changed == 0) {
			return false;
		}
		this.outbox.append(EVENT_TYPE, episode.id(), Map.of("episodeId", episode.id(), "seriesId", episode.seriesId(),
				"publishAt", episode.publishAt().toInstant(ZoneOffset.UTC).toString()));
		return true;
	}

}
