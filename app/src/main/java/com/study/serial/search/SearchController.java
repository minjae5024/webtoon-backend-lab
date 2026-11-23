package com.study.serial.search;

import java.util.List;
import java.util.Map;

import com.study.serial.search.MoodSearchService.MoodResult;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnBooleanProperty(name = "app.search.enabled")
class SearchController {

	private final MoodSearchService search;

	private final SeriesIndexer indexer;

	SearchController(MoodSearchService search, SeriesIndexer indexer) {
		this.search = search;
		this.indexer = indexer;
	}

	@GetMapping("/search/mood")
	List<MoodResult> mood(@RequestParam @NotBlank @Size(max = 100) String q,
			@RequestParam(defaultValue = "10") @Min(1) @Max(50) int size) {
		return this.search.search(q.strip(), size);
	}

	/** 색인을 뒤에서 시작한다. CLOVA 임베딩이면 비용이 들므로 실행 전에 예상 비용을 확인한다. */
	@PostMapping("/admin/search/reindex")
	ResponseEntity<Map<String, Object>> reindex(@RequestParam(defaultValue = "true") boolean onlyMissing) {
		boolean started = this.indexer.startAsync(onlyMissing);
		return ResponseEntity.status(started ? 202 : 409).body(Map.of("started", started));
	}

	@GetMapping("/admin/search/reindex")
	SeriesIndexer.Status reindexStatus() {
		return this.indexer.status();
	}

}
