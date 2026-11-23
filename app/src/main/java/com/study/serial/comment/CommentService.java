package com.study.serial.comment;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 댓글 작성은 LLM을 기다리지 않는다. 규칙으로 바로 걸러지는 것만 막고 나머지는 PENDING으로 저장해 즉시 응답한다.
 * 판별은 worker의 {@link ModerationWorker}가 따로 한다. LLM이 느리거나 멈춰도 댓글 작성 응답 시간은 그대로다.
 */
@Service
public class CommentService {

	/** 외부 링크는 판별을 기다리지 않고 막는다 */
	static final Pattern LINK = Pattern.compile("(https?://|www\\.)", Pattern.CASE_INSENSITIVE);

	public record CommentView(long id, long episodeId, long memberId, String content, String status,
			Instant createdAt) {
	}

	private final JdbcClient jdbc;

	private final ModerationSettings settings;

	private final Clock clock;

	CommentService(JdbcClient jdbc, ModerationSettings settings, Clock clock) {
		this.jdbc = jdbc;
		this.settings = settings;
		this.clock = clock;
	}

	@Transactional
	public CommentView create(long memberId, long episodeId, String content) {
		LocalDateTime now = LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
		boolean visible = this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM episode WHERE id = ? AND publish_at <= ?)")
			.params(episodeId, now)
			.query(Boolean.class)
			.single();
		if (!visible) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		String text = content.strip();
		boolean link = LINK.matcher(text).find();
		String status = link ? "BLOCKED" : "PENDING";

		KeyHolder key = new GeneratedKeyHolder();
		this.jdbc.sql("""
				INSERT INTO episode_comment (episode_id, member_id, content, moderation_status, moderation_reason, created_at)
				VALUES (?, ?, ?, ?, ?, ?)
				""").params(episodeId, memberId, text, status, link ? "RULE_LINK" : null, now).update(key);
		return new CommentView(key.getKey().longValue(), episodeId, memberId, text, status,
				now.toInstant(ZoneOffset.UTC));
	}

	/** 최신순. 차단과 검토 대기는 빼고, PENDING은 설정에 따라 보여 준다. */
	@Transactional(readOnly = true)
	public List<CommentView> list(long episodeId, long beforeId, int size) {
		List<String> statuses = this.settings.isShowPending() ? List.of("APPROVED", "PENDING") : List.of("APPROVED");
		return this.jdbc.sql("""
				SELECT id, episode_id, member_id, content, moderation_status, created_at FROM episode_comment
				WHERE episode_id = :episodeId AND id < :beforeId AND moderation_status IN (:statuses)
				ORDER BY id DESC LIMIT :size
				""")
			.param("episodeId", episodeId)
			.param("beforeId", beforeId)
			.param("statuses", statuses)
			.param("size", size)
			.query((rs, i) -> new CommentView(rs.getLong("id"), rs.getLong("episode_id"), rs.getLong("member_id"),
					rs.getString("content"), rs.getString("moderation_status"),
					rs.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC)))
			.list();
	}

}
