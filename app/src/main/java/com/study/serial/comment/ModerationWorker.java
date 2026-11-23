package com.study.serial.comment;

import java.util.List;
import java.util.Map;

import com.study.serial.comment.ClovaModerator.Pending;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * PENDING 댓글을 오래된 것부터 묶음으로 판별한다. episode_comment의 (moderation_status, id) 인덱스가 큐 역할을 한다.
 *
 * LLM이 실패하거나 느리면 그 묶음은 PENDING으로 두고 이번 실행을 끝낸다. 다음 실행에서 다시 시도한다.
 * 성공한 응답에 빠진 댓글은 NEEDS_REVIEW로 넘긴다. 같은 댓글을 끝없이 다시 보내지 않기 위해서다.
 */
@Component
public class ModerationWorker {

	private static final Logger log = LoggerFactory.getLogger(ModerationWorker.class);

	private final JdbcClient jdbc;

	private final ClovaModerator moderator;

	private final CircuitBreaker circuitBreaker;

	private final RateLimiter rateLimiter;

	private final ModerationSettings settings;

	private final MeterRegistry registry;

	ModerationWorker(JdbcClient jdbc, ClovaModerator moderator, CircuitBreaker clovaCircuitBreaker,
			RateLimiter clovaRateLimiter, ModerationSettings settings, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.moderator = moderator;
		this.circuitBreaker = clovaCircuitBreaker;
		this.rateLimiter = clovaRateLimiter;
		this.settings = settings;
		this.registry = registry;
	}

	/** 판별을 마친 댓글 수를 돌려준다. */
	public int moderatePending() {
		int done = 0;
		for (int batch = 0; batch < this.settings.getMaxBatchesPerRun(); batch++) {
			List<Pending> pending = this.jdbc.sql("""
					SELECT id, content FROM episode_comment WHERE moderation_status = 'PENDING' ORDER BY id LIMIT ?
					""").param(this.settings.getBatchSize()).query((rs, i) -> new Pending(rs.getLong("id"),
					rs.getString("content"))).list();
			if (pending.isEmpty()) {
				break;
			}
			if (!this.rateLimiter.acquirePermission()) {
				outcome("rate_limited");
				break;
			}
			Map<Long, CommentLabel> labels;
			try {
				labels = this.circuitBreaker.executeSupplier(() -> this.moderator.classify(pending));
			}
			catch (CallNotPermittedException e) {
				outcome("circuit_open");
				break;
			}
			catch (RuntimeException e) {
				outcome("failed");
				log.debug("moderation call failed: {}", e.getMessage());
				break;
			}
			outcome("success");
			for (Pending comment : pending) {
				CommentLabel label = labels.get(comment.id());
				String status = label == null ? "NEEDS_REVIEW" : label.status;
				String reason = label == null ? "NOT_CLASSIFIED" : label.reason;
				this.jdbc.sql("""
						UPDATE episode_comment SET moderation_status = ?, moderation_reason = ?
						WHERE id = ? AND moderation_status = 'PENDING'
						""").params(status, reason, comment.id()).update();
				this.registry.counter("moderation.result", "label", label == null ? "none" : label.name()).increment();
				done++;
			}
		}
		return done;
	}

	private void outcome(String outcome) {
		this.registry.counter("moderation.call", "outcome", outcome).increment();
	}

}
