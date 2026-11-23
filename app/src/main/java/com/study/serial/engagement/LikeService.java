package com.study.serial.engagement;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 좋아요. 누가 눌렀는지는 episode_like 행이 원본이고, 좋아요 수는 같은 트랜잭션에서 함께 고친다.
 *
 * 좋아요는 조회보다 훨씬 드물어 원본을 바로 고친다. 인기 회차의 행 경합이 측정에서 문제가 되면 조회수와 같은
 * 버킷 방식으로 바꾼다. 좋아요 수가 어긋나는 경우는 매일 대조 보정 작업이 고친다.
 */
@Service
public class LikeService {

	public record LikeState(long episodeId, boolean liked, long likeCount) {
	}

	private final JdbcClient jdbc;

	private final Clock clock;

	LikeService(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Transactional
	public LikeState like(long memberId, long episodeId) {
		requireVisible(episodeId);
		int inserted = this.jdbc.sql("INSERT IGNORE INTO episode_like (episode_id, member_id) VALUES (?, ?)")
			.params(episodeId, memberId)
			.update();
		if (inserted == 1) {
			this.jdbc.sql("UPDATE episode_stat SET like_count = like_count + 1 WHERE episode_id = ?")
				.param(episodeId)
				.update();
		}
		return new LikeState(episodeId, true, likeCount(episodeId));
	}

	@Transactional
	public LikeState unlike(long memberId, long episodeId) {
		requireVisible(episodeId);
		int deleted = this.jdbc.sql("DELETE FROM episode_like WHERE episode_id = ? AND member_id = ?")
			.params(episodeId, memberId)
			.update();
		if (deleted == 1) {
			this.jdbc.sql("UPDATE episode_stat SET like_count = like_count - 1 WHERE episode_id = ? AND like_count > 0")
				.param(episodeId)
				.update();
		}
		return new LikeState(episodeId, false, likeCount(episodeId));
	}

	private void requireVisible(long episodeId) {
		LocalDateTime now = LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
		boolean visible = this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM episode WHERE id = ? AND publish_at <= ?)")
			.params(episodeId, now)
			.query(Boolean.class)
			.single();
		if (!visible) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
	}

	private long likeCount(long episodeId) {
		return this.jdbc.sql("SELECT like_count FROM episode_stat WHERE episode_id = ?")
			.param(episodeId)
			.query(Long.class)
			.optional()
			.orElse(0L);
	}

}
