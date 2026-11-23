package com.study.serial.catalog;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회차를 미리 등록해 둔다. 공개 시각은 정각만 받는다.
 * 공개 시각이 정해진 단위여야 다음 공개 시각을 미리 알 수 있고, 그래야 캐시를 미리 채울 수 있다. (docs/design.md 3.4)
 */
@Service
public class EpisodeRegistrationService {

	private final JdbcClient jdbc;

	private final Clock clock;

	EpisodeRegistrationService(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public record Command(long seriesId, String title, int price, Instant publishAt) {
	}

	@Transactional
	public long register(Command command) {
		LocalDateTime publishAt = LocalDateTime.ofInstant(command.publishAt(), ZoneOffset.UTC);
		if (!publishAt.isAfter(LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC)))) {
			throw new ApiException(ErrorCode.INVALID_REQUEST, "공개 시각은 현재보다 뒤여야 한다");
		}
		if (publishAt.getMinute() != 0 || publishAt.getSecond() != 0 || publishAt.getNano() != 0) {
			throw new ApiException(ErrorCode.INVALID_REQUEST, "공개 시각은 정각이어야 한다");
		}

		// 작품 행을 잠가 같은 작품의 회차 번호 부여를 한 줄로 세운다. 회차 번호 유니크 제약이 마지막 방어선이다.
		this.jdbc.sql("SELECT id FROM series WHERE id = ? FOR UPDATE")
			.param(command.seriesId())
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "작품이 없다"));
		int episodeNo = this.jdbc.sql("SELECT COALESCE(MAX(episode_no), 0) + 1 FROM episode WHERE series_id = ?")
			.param(command.seriesId())
			.query(Integer.class)
			.single();

		KeyHolder key = new GeneratedKeyHolder();
		this.jdbc.sql("""
				INSERT INTO episode (series_id, episode_no, title, content_url, price, publish_at, status)
				VALUES (?, ?, ?, ?, ?, ?, 'SCHEDULED')
				""")
			.params(command.seriesId(), episodeNo, command.title(),
					"/content/" + command.seriesId() + "/" + episodeNo, command.price(), publishAt)
			.update(key);
		long episodeId = key.getKey().longValue();
		this.jdbc.sql("INSERT INTO episode_stat (episode_id) VALUES (?)").param(episodeId).update();
		return episodeId;
	}

}
