package com.study.serial.catalog;

import java.net.URI;
import java.time.Instant;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인증이 없으므로 외부에서는 nginx가 /admin 경로를 막는다. (docs/design.md 8.2)
 */
@RestController
class AdminEpisodeController {

	private final EpisodeRegistrationService registration;

	AdminEpisodeController(EpisodeRegistrationService registration) {
		this.registration = registration;
	}

	record Request(@NotNull @Positive Long seriesId, @NotBlank @Size(max = 100) String title,
			@Min(0) @Max(10_000) int price, @NotNull Instant publishAt) {
	}

	@PostMapping("/admin/episodes")
	ResponseEntity<Map<String, Long>> register(@Valid @RequestBody Request request) {
		long id = this.registration.register(new EpisodeRegistrationService.Command(request.seriesId(),
				request.title(), request.price(), request.publishAt()));
		return ResponseEntity.created(URI.create("/episodes/" + id)).body(Map.of("id", id));
	}

}
