package com.study.serial.purchase;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 구매 여부는 원본에서 읽는다. 트랜잭션 없이 실행하므로 라우팅 프록시가 원본 커넥션을 준다.
 * 복제본에서 읽으면 방금 구매한 회차가 복제 지연 동안 잠긴 채로 보인다. (docs/design.md 6.3)
 */
@Component
public class PurchaseLookup {

	private final JdbcClient jdbc;

	PurchaseLookup(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public boolean hasPurchased(long memberId, long episodeId) {
		return this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM purchase WHERE member_id = ? AND episode_id = ?)")
			.params(memberId, episodeId)
			.query(Boolean.class)
			.single();
	}

}
