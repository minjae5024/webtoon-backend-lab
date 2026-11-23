package com.study.serial.notification;

/** Kafka 메시지. 값은 JSON 문자열로 보낸다. */
final class NotificationMessages {

	static final String EPISODE_PUBLISHED = "episode.published";

	static final String NOTIFICATION_SEND = "notification.send";

	static final String DLQ_SUFFIX = ".dlq";

	private NotificationMessages() {
	}

	/** 아웃박스의 EPISODE_PUBLISHED 이벤트 본문과 같다. */
	record EpisodePublished(long episodeId, long seriesId, String publishAt) {
	}

	/** 한 작품의 구독자 중 회원 번호가 (afterMemberId, toMemberId] 인 범위에 보낼 알림. */
	record NotificationBatch(long episodeId, long seriesId, long afterMemberId, long toMemberId) {
	}

}
