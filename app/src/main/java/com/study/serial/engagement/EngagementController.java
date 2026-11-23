package com.study.serial.engagement;

import java.util.List;

import com.study.serial.common.web.CurrentMember;
import com.study.serial.engagement.LikeService.LikeState;
import com.study.serial.engagement.RankingService.RankedEpisode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EngagementController {

	private final LikeService likes;

	private final RankingService rankings;

	EngagementController(LikeService likes, RankingService rankings) {
		this.likes = likes;
		this.rankings = rankings;
	}

	@PostMapping("/episodes/{episodeId}/like")
	LikeState like(@CurrentMember long memberId, @PathVariable long episodeId) {
		return this.likes.like(memberId, episodeId);
	}

	@DeleteMapping("/episodes/{episodeId}/like")
	LikeState unlike(@CurrentMember long memberId, @PathVariable long episodeId) {
		return this.likes.unlike(memberId, episodeId);
	}

	@GetMapping("/rankings/realtime")
	List<RankedEpisode> realtime(@RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
		return this.rankings.top(size);
	}

}
