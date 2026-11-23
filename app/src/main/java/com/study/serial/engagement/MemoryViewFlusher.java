package com.study.serial.engagement;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PreDestroy;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * MEMORY 방식에서 인스턴스에 모은 조회수를 몇 초마다 DB에 더한다. api 인스턴스마다 돈다.
 * 정상 종료할 때도 한 번 반영한다. 비정상 종료하면 반영하지 못한 만큼 잃는다.
 */
@Component
class MemoryViewFlusher {

	private final ViewCounter counter;

	private final JdbcTemplate jdbc;

	MemoryViewFlusher(ViewCounter counter, JdbcTemplate jdbc) {
		this.counter = counter;
		this.jdbc = jdbc;
	}

	@Scheduled(fixedDelayString = "${app.views.memory-flush-interval:5s}")
	@PreDestroy
	int flush() {
		Map<Long, Long> drained = this.counter.drainPending();
		if (drained.isEmpty()) {
			return 0;
		}
		List<Object[]> rows = new ArrayList<>();
		drained.forEach((episodeId, count) -> rows.add(new Object[] { count, episodeId }));
		this.jdbc.batchUpdate("UPDATE episode_stat SET view_count = view_count + ? WHERE episode_id = ?", rows);
		return rows.size();
	}

}
