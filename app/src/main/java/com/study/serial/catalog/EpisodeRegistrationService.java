package com.study.serial.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.time.DbTime;
import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회차를 미리 등록하고, 공개 시각을 바꾼다. (ADR 0017)
 *
 * 공개 시각은 분 단위로 받는다(초는 0). 작품마다 달라도 된다. 지켜야 할 규칙은 둘이다.
 * <ol>
 * <li>같은 작품에서 회차 번호 순서와 공개 순서가 같다. 앞 회차보다 먼저 공개할 수 없다. 회차 목록의 캐시 키가
 * "지금 보이는 마지막 회차 번호"를 버전으로 쓰므로, 이 번호 하나가 보이는 회차 집합을 정해야 한다.</li>
 * <li>등록과 변경은 공개 시각보다 리드(기본 2분) 앞서서만 받는다. 바뀌기 전에 만든 캐시 항목은 길어야 사전 적재 리드(1분)
 * + 캐시 TTL(1분) 동안 남으므로, 바뀐 공개 시각에는 이미 사라졌다. 복제본이 늦어 옛 값이 다시 캐시돼도 마찬가지다.
 * 그래서 커밋 뒤의 무효화가 늦거나 실패해도 공개 순간의 답은 틀리지 않는다.</li>
 * </ol>
 */
@Service
public class EpisodeRegistrationService {

	private final JdbcClient jdbc;

	private final Clock clock;

	private final CatalogEviction eviction;

	private final CacheSettings cacheSettings;

	private final Duration scheduleLead;

	EpisodeRegistrationService(JdbcClient jdbc, Clock clock, CatalogEviction eviction, CacheSettings cacheSettings,
			@Value("${app.catalog.schedule-lead:2m}") Duration scheduleLead) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.eviction = eviction;
		this.cacheSettings = cacheSettings;
		this.scheduleLead = scheduleLead;
	}

	public record Command(long seriesId, String title, int price, Instant publishAt) {
	}

	record EpisodeSlot(int episodeNo, LocalDateTime publishAt) {
	}

	@Transactional
	public long register(Command command) {
		LocalDateTime publishAt = checkPublishAt(command.publishAt());
		lockSeries(command.seriesId());
		Optional<EpisodeSlot> last = this.jdbc.sql("""
				SELECT episode_no, publish_at FROM episode WHERE series_id = ? ORDER BY episode_no DESC LIMIT 1
				""")
			.param(command.seriesId())
			.query((rs, i) -> new EpisodeSlot(rs.getInt("episode_no"), DbTime.read(rs, "publish_at")))
			.optional();
		if (last.isPresent() && publishAt.isBefore(last.get().publishAt())) {
			throw new ApiException(ErrorCode.CONFLICT,
					"공개 시각은 앞 회차(" + last.get().episodeNo() + "화)의 공개 시각보다 이를 수 없다");
		}
		int episodeNo = last.map(EpisodeSlot::episodeNo).orElse(0) + 1;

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
		this.eviction.afterCommit(command.seriesId(), episodeId, episodeNo, List.of(command.publishAt()));
		return episodeId;
	}

	/** 공개 전 회차의 공개 시각을 바꾼다. 공개까지 리드보다 적게 남았으면 바꿀 수 없다. */
	@Transactional
	public void reschedule(long episodeId, Instant newPublishAt) {
		LocalDateTime publishAt = checkPublishAt(newPublishAt);
		long seriesId = this.jdbc.sql("SELECT series_id FROM episode WHERE id = ?")
			.param(episodeId)
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "회차가 없다"));
		lockSeries(seriesId);

		record Current(int episodeNo, LocalDateTime publishAt, String status) {
		}
		Current current = this.jdbc.sql("SELECT episode_no, publish_at, status FROM episode WHERE id = ?")
			.param(episodeId)
			.query((rs, i) -> new Current(rs.getInt("episode_no"), DbTime.read(rs, "publish_at"), rs.getString("status")))
			.single();
		if (!"SCHEDULED".equals(current.status()) || current.publishAt().isBefore(earliestAllowed())) {
			throw new ApiException(ErrorCode.CONFLICT, "공개 " + lead().toSeconds() + "초 전부터는 공개 시각을 바꿀 수 없다");
		}
		Optional<LocalDateTime> previous = neighbor(seriesId, current.episodeNo(), true);
		Optional<LocalDateTime> next = neighbor(seriesId, current.episodeNo(), false);
		if (previous.isPresent() && publishAt.isBefore(previous.get())) {
			throw new ApiException(ErrorCode.CONFLICT, "공개 시각은 앞 회차의 공개 시각보다 이를 수 없다");
		}
		if (next.isPresent() && publishAt.isAfter(next.get())) {
			throw new ApiException(ErrorCode.CONFLICT, "공개 시각은 다음 회차의 공개 시각보다 늦을 수 없다");
		}

		this.jdbc.sql("UPDATE episode SET publish_at = ? WHERE id = ?").params(publishAt, episodeId).update();
		this.eviction.afterCommit(seriesId, episodeId, current.episodeNo(),
				List.of(DbTime.toInstant(current.publishAt()), newPublishAt));
	}

	/**
	 * 리드는 설정값과 "사전 적재 리드 + 캐시 TTL" 가운데 큰 값이다. 캐시 TTL을 늘려도 규칙 2가 깨지지 않게 한다.
	 */
	Duration lead() {
		Duration minimum = this.cacheSettings.getPrewarmLead().plus(this.cacheSettings.getTtl());
		return this.scheduleLead.compareTo(minimum) >= 0 ? this.scheduleLead : minimum;
	}

	private LocalDateTime earliestAllowed() {
		return DbTime.now(this.clock).plus(lead());
	}

	private LocalDateTime checkPublishAt(Instant at) {
		LocalDateTime publishAt = DbTime.fromInstant(at);
		if (publishAt.getSecond() != 0 || publishAt.getNano() != 0) {
			throw new ApiException(ErrorCode.INVALID_REQUEST, "공개 시각은 분 단위여야 한다(초는 0)");
		}
		if (publishAt.isBefore(earliestAllowed())) {
			throw new ApiException(ErrorCode.INVALID_REQUEST,
					"공개 시각은 지금부터 " + lead().toSeconds() + "초 뒤 이후여야 한다");
		}
		return publishAt;
	}

	/** 작품 행을 잠가 같은 작품의 회차 번호 부여와 일정 변경을 한 줄로 세운다. 회차 번호 유니크 제약이 마지막 방어선이다 */
	private void lockSeries(long seriesId) {
		this.jdbc.sql("SELECT id FROM series WHERE id = ? FOR UPDATE")
			.param(seriesId)
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "작품이 없다"));
	}

	private Optional<LocalDateTime> neighbor(long seriesId, int episodeNo, boolean before) {
		String sql = before
				? "SELECT publish_at FROM episode WHERE series_id = ? AND episode_no < ? ORDER BY episode_no DESC LIMIT 1"
				: "SELECT publish_at FROM episode WHERE series_id = ? AND episode_no > ? ORDER BY episode_no LIMIT 1";
		return this.jdbc.sql(sql)
			.params(seriesId, episodeNo)
			.query((rs, i) -> DbTime.read(rs, "publish_at"))
			.optional();
	}

}
