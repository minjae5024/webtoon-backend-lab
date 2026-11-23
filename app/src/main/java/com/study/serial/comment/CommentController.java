package com.study.serial.comment;

import java.net.URI;
import java.util.List;

import com.study.serial.comment.CommentService.CommentView;
import com.study.serial.common.web.CurrentMember;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CommentController {

	record Request(@NotBlank @Size(max = 500) String content) {
	}

	private final CommentService comments;

	CommentController(CommentService comments) {
		this.comments = comments;
	}

	@PostMapping("/episodes/{episodeId}/comments")
	ResponseEntity<CommentView> create(@CurrentMember long memberId, @PathVariable long episodeId,
			@Valid @RequestBody Request request) {
		CommentView created = this.comments.create(memberId, episodeId, request.content());
		return ResponseEntity.created(URI.create("/episodes/" + episodeId + "/comments/" + created.id())).body(created);
	}

	@GetMapping("/episodes/{episodeId}/comments")
	List<CommentView> list(@PathVariable long episodeId,
			@RequestParam(defaultValue = "" + Long.MAX_VALUE) long beforeId,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return this.comments.list(episodeId, beforeId, size);
	}

}
