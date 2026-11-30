package com.study.serial.catalog;

import java.util.List;

import com.study.serial.catalog.CatalogDtos.EpisodeDetail;
import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.catalog.CatalogReader.Fresh;
import com.study.serial.common.web.CurrentMember;
import com.study.serial.engagement.ViewCounter;
import com.study.serial.purchase.PurchaseLookup;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CatalogController {

	private final CatalogReader catalog;

	private final PurchaseLookup purchases;

	private final ViewCounter views;

	CatalogController(CatalogReader catalog, PurchaseLookup purchases, ViewCounter views) {
		this.catalog = catalog;
		this.purchases = purchases;
		this.views = views;
	}

	@GetMapping("/series")
	ResponseEntity<Page<SeriesSummary>> series(
			@RequestParam(required = false) @Pattern(regexp = "MON|TUE|WED|THU|FRI|SAT|SUN") String day,
			@RequestParam(required = false) String genre, @RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return cacheable(this.catalog.listSeries(day, genre, page, size));
	}

	@GetMapping("/series/{seriesId}")
	ResponseEntity<SeriesDetail> series(@PathVariable long seriesId) {
		return cacheable(this.catalog.getSeries(seriesId));
	}

	@GetMapping("/series/{seriesId}/episodes")
	ResponseEntity<Page<EpisodeSummary>> episodes(@PathVariable long seriesId,
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return cacheable(this.catalog.listEpisodes(seriesId, page, size));
	}

	@GetMapping("/updates/today")
	ResponseEntity<List<TodayEpisode>> today() {
		return cacheable(this.catalog.todayEpisodes());
	}

	/**
	 * 회차 정보는 캐시나 복제본에서, 구매 여부는 원본에서 읽는다. 둘을 한 트랜잭션으로 묶지 않는 이유다.
	 * 유료 회차를 구매하지 않았으면 402와 함께 회차 정보만 돌려준다.
	 */
	@GetMapping("/episodes/{episodeId}")
	ResponseEntity<EpisodeDetail> episode(@CurrentMember long memberId, @PathVariable long episodeId) {
		EpisodeView view = this.catalog.getVisibleEpisode(episodeId);
		boolean readable = view.free() || this.purchases.hasPurchased(memberId, episodeId);
		EpisodeDetail body = EpisodeDetail.of(view, readable);
		if (readable) {
			// 본문을 내준 조회만 센다
			this.views.record(episodeId);
		}
		return readable ? ResponseEntity.ok(body) : ResponseEntity.status(402).body(body);
	}

	/**
	 * 회원과 관계없는 목록은 CDN이나 브라우저가 캐시해도 된다. 기간은 min(캐시 TTL, 다음 공개 - 지금)이라 공개 뒤에 옛 목록을
	 * 주지 않는다(ADR 0017). 회차 본문은 회원마다 응답이 달라 붙이지 않는다.
	 */
	private static <T> ResponseEntity<T> cacheable(Fresh<T> fresh) {
		return ResponseEntity.ok().cacheControl(CacheControl.maxAge(fresh.maxAge()).cachePublic()).body(fresh.body());
	}

}
