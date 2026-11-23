package com.study.serial.comment;

import java.util.Locale;

/**
 * 판별 결과와 댓글 상태의 대응. 비판은 부정적이어도 허용한다. 스포일러는 보이되 사유를 남긴다.
 */
enum CommentLabel {

	NORMAL("APPROVED", null), CRITICISM("APPROVED", null), SPOILER("APPROVED", "SPOILER"), AD("BLOCKED", "AD"),
	ABUSE("BLOCKED", "ABUSE");

	final String status;

	final String reason;

	CommentLabel(String status, String reason) {
		this.status = status;
		this.reason = reason;
	}

	static CommentLabel parse(String value) {
		try {
			return value == null ? null : valueOf(value.trim().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

}
