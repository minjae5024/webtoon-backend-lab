package com.study.serial.catalog;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

import com.study.serial.common.cache.CacheAside;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 회차 일정이 바뀌면 그 작품과 그날의 캐시를 지운다. (ADR 0017)
 *
 * 커밋 뒤에 지운다. 커밋 전에 지우면 그 사이 다른 요청이 옛 값을 다시 캐시한다.
 * 이 무효화는 바뀐 일정을 바로 반영하기 위한 것이다. 지우기가 실패하거나 복제본이 늦어 옛 값이 다시 캐시돼도,
 * 등록·변경을 공개 시각보다 충분히 앞서서만 받으므로(EpisodeRegistrationService) 옛 값은 공개 전에 사라진다.
 * 작품 목록(요일 목록)의 키는 쪽과 크기마다 따로라 이름으로 지울 수 없다. 이 키는 TTL로 사라진다.
 */
@Component
class CatalogEviction {

	private final CacheAside cache;

	CatalogEviction(CacheAside cache) {
		this.cache = cache;
	}

	/**
	 * @param publishTimes 바뀌기 전과 뒤의 공개 시각. 그날 일정 키를 지우는 데 쓴다
	 */
	void afterCommit(long seriesId, long episodeId, int episodeNo, Collection<Instant> publishTimes) {
		Set<String> keys = new LinkedHashSet<>();
		keys.add(CatalogKeys.schedule(seriesId));
		keys.add(CatalogKeys.episode(episodeId));
		// 사전 적재가 공개 1분 전에 만든 새 버전 첫 쪽. 일정 변경은 그보다 앞서서만 받으므로 보통은 없다
		keys.add(CatalogKeys.episodes(seriesId, episodeNo, 0, CatalogPrewarmer.FIRST_PAGE_SIZE));
		for (Instant t : publishTimes) {
			keys.add(CatalogKeys.today(CatalogQueries.serviceDate(t)));
		}
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			this.cache.evict(keys);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				CatalogEviction.this.cache.evict(keys);
			}
		});
	}

}
