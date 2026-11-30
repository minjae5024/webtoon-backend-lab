package com.study.serial.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;

import com.study.serial.catalog.CatalogReader.EpisodeLookup;
import com.study.serial.common.cache.CacheAside;
import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.common.time.DbTime;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 곧 공개될 회차의 캐시를 공개 전에 채운다. (ADR 0017, docs/design.md 6.1)
 *
 * 10초마다 앞으로 2분(lookahead) 안에 공개될 SCHEDULED 회차를 찾는다. 공개까지 1분(lead) 이하로 남은 회차마다
 * 그 작품의 새 버전 목록 첫 쪽, 작품 일정, 회차 행, 작품 정보, 그날 일정을 채운다. TTL은 공개 시각 + 캐시 TTL이다.
 * 공개 순간 몰리는 요청은 이 키들을 읽어 DB에 가지 않는다. 미리 채우지 않은 키는 처음 요청될 때 분산 락으로 한 번만 읽는다.
 *
 * 값은 원본에서 읽는다(트랜잭션 없이 CatalogQueries를 부른다). 공개 뒤까지 남아 있는 키는 건드리지 않는다.
 * 값이 DB 상태로만 정해지므로 여러 서버가 동시에 돌거나 같은 회차를 여러 번 채워도 결과가 같다(멱등).
 */
@Component
public class CatalogPrewarmer {

	static final int FIRST_PAGE_SIZE = 20;

	private static final Logger log = LoggerFactory.getLogger(CatalogPrewarmer.class);

	private final CatalogQueries queries;

	private final CacheAside cache;

	private final CacheSettings settings;

	private final JdbcClient jdbc;

	private final Clock clock;

	private final Counter written;

	CatalogPrewarmer(CatalogQueries queries, CacheAside cache, CacheSettings settings, JdbcClient jdbc, Clock clock,
			MeterRegistry registry) {
		this.queries = queries;
		this.cache = cache;
		this.settings = settings;
		this.jdbc = jdbc;
		this.clock = clock;
		this.written = Counter.builder("catalog.prewarm.keys").description("사전 적재로 새로 넣은 캐시 키 수").register(registry);
	}

	record Due(long id, long seriesId, Instant publishAt) {
	}

	/** 곧 공개될 회차의 키를 채우고 새로 넣은 키 수를 돌려준다. PREWARM이 아니면 아무것도 하지 않는다. */
	public int prewarmUpcoming() {
		if (this.settings.getStrategy() != CacheStrategy.PREWARM) {
			return 0;
		}
		Instant now = this.clock.instant();
		// 인덱스 idx_episode_status_publish_at(status, publish_at)의 좁은 범위만 읽는다
		List<Due> due = this.jdbc.sql("""
				SELECT id, series_id, publish_at FROM episode
				WHERE status = 'SCHEDULED' AND publish_at BETWEEN ? AND ?
				ORDER BY publish_at, id
				""")
			.params(DbTime.fromInstant(now), DbTime.fromInstant(now.plus(this.settings.getPrewarmLookahead())))
			.query((rs, i) -> new Due(rs.getLong("id"), rs.getLong("series_id"), DbTime.readInstant(rs, "publish_at")))
			.list();

		int count = 0;
		int episodes = 0;
		for (Due episode : due) {
			Duration untilPublish = Duration.between(now, episode.publishAt());
			if (untilPublish.compareTo(this.settings.getPrewarmLead()) > 0) {
				continue;
			}
			episodes++;
			count += prewarm(episode, now, untilPublish);
		}
		if (count > 0) {
			this.written.increment(count);
			log.info("prewarmed {} keys for {} episodes publishing within {}", count, episodes,
					this.settings.getPrewarmLead());
		}
		return count;
	}

	private int prewarm(Due episode, Instant now, Duration untilPublish) {
		Duration ttl = untilPublish.plus(this.settings.getTtl());
		// 공개 뒤 이만큼은 남아 있어야 공개 순간의 몰림을 받는다. 그보다 짧게 남은 키는 다시 채운다
		Duration keep = untilPublish.plus(this.settings.getTtl().dividedBy(2));
		long seriesId = episode.seriesId();
		SeriesSchedule schedule = this.queries.findSchedule(seriesId, DbTime.fromInstant(now));
		int version = schedule.visibleNoAt(episode.publishAt());
		LocalDate day = CatalogQueries.serviceDate(episode.publishAt());

		int count = 0;
		count += ensure(CatalogKeys.schedule(seriesId), keep, ttl, () -> schedule);
		count += ensure(CatalogKeys.episodes(seriesId, version, 0, FIRST_PAGE_SIZE), keep, ttl,
				() -> this.queries.findEpisodePage(seriesId, version, 0, FIRST_PAGE_SIZE));
		count += ensure(CatalogKeys.episode(episode.id()), keep, ttl,
				() -> new EpisodeLookup(this.queries.findEpisode(episode.id()).orElse(null)));
		count += ensure(CatalogKeys.series(seriesId), keep, ttl, () -> this.queries.findSeries(seriesId).orElse(null));
		count += ensure(CatalogKeys.today(day), keep, ttl, () -> this.queries.findDaySchedule(day));
		return count;
	}

	private int ensure(String key, Duration keep, Duration ttl, Supplier<?> loader) {
		return this.cache.ensure(key, keep, ttl, loader) ? 1 : 0;
	}

}
