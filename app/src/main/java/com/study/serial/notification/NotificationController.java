package com.study.serial.notification;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.study.serial.common.web.CurrentMember;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class NotificationController {

	record NotificationItem(long id, long episodeId, String type, java.time.Instant createdAt) {
	}

	private final JdbcClient jdbc;

	private final DlqReplayer replayer;

	NotificationController(JdbcClient jdbc, DlqReplayer replayer) {
		this.jdbc = jdbc;
		this.replayer = replayer;
	}

	/** 알림함. 최신순으로 size개, beforeId보다 오래된 것부터 이어 본다. */
	@GetMapping("/members/me/notifications")
	@Transactional(readOnly = true)
	public List<NotificationItem> notifications(@CurrentMember long memberId,
			@RequestParam(defaultValue = "" + Long.MAX_VALUE) long beforeId,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return this.jdbc.sql("""
				SELECT id, episode_id, type, created_at FROM notification
				WHERE member_id = ? AND id < ? ORDER BY id DESC LIMIT ?
				""")
			.params(memberId, beforeId, size)
			.query((rs, i) -> new NotificationItem(rs.getLong("id"), rs.getLong("episode_id"), rs.getString("type"),
					rs.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC)))
			.list();
	}

	/** 원인을 고친 뒤 DLQ의 발송 메시지를 되돌린다. 외부에서는 nginx가 /admin을 막는다. */
	@PostMapping("/admin/notifications/dlq/replay")
	Map<String, Integer> replay(@RequestParam(defaultValue = "1000") @Min(1) @Max(100_000) int max) throws Exception {
		return Map.of("replayed", this.replayer.replay(max));
	}

}
