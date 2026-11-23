package com.study.serial.support;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.simple.JdbcClient;

/** 테스트 데이터를 SQL로 바로 넣는다. 시각 인자는 UTC다. */
public class Fixtures {

	private final JdbcClient jdbc;

	public Fixtures(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public void series(long id, String publishDay) {
		this.jdbc.sql("""
				INSERT INTO series (id, title, author_name, genre, synopsis, publish_day, status)
				VALUES (?, ?, '작가', '로맨스', '소개', ?, 'ONGOING')
				""").params(id, "작품 " + id, publishDay).update();
	}

	public void episode(long id, long seriesId, int episodeNo, int price, String publishAtUtc) {
		LocalDateTime publishAt = LocalDateTime.ofInstant(Instant.parse(publishAtUtc), ZoneOffset.UTC);
		boolean published = !publishAt.isAfter(LocalDateTime.ofInstant(Instant.parse("2026-11-27T12:00:00Z"),
				ZoneOffset.UTC));
		this.jdbc.sql("""
				INSERT INTO episode (id, series_id, episode_no, title, content_url, price, publish_at, status)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""")
			.params(id, seriesId, episodeNo, episodeNo + "화", "/content/" + seriesId + "/" + episodeNo, price,
					publishAt, published ? "PUBLISHED" : "SCHEDULED")
			.update();
		this.jdbc.sql("INSERT INTO episode_stat (episode_id) VALUES (?)").param(id).update();
	}

	public void member(long id, long balance) {
		this.jdbc.sql("INSERT INTO member (id, nickname) VALUES (?, ?)").params(id, "회원" + id).update();
		this.jdbc.sql("INSERT INTO wallet (member_id, balance) VALUES (?, ?)").params(id, balance).update();
		if (balance > 0) {
			this.jdbc.sql("INSERT INTO wallet_ledger (member_id, amount, reason) VALUES (?, ?, 'CHARGE')")
				.params(id, balance)
				.update();
		}
	}

	public void purchase(long memberId, long episodeId, int price) {
		this.jdbc.sql("INSERT INTO purchase (member_id, episode_id, price) VALUES (?, ?, ?)")
			.params(memberId, episodeId, price)
			.update();
	}

	/** 작품 9에 이미 공개된 유료 회차(300원) count개를 만든다. 회차 번호는 101부터다. */
	public void paidEpisodes(int count) {
		series(9, "SUN");
		for (int i = 0; i < count; i++) {
			episode(101 + i, 9, i + 1, 300, "2026-11-01T13:00:00Z");
		}
	}

	public long balance(long memberId) {
		return this.jdbc.sql("SELECT balance FROM wallet WHERE member_id = ?").param(memberId).query(Long.class).single();
	}

	public long ledgerTotal(long memberId) {
		return this.jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM wallet_ledger WHERE member_id = ?")
			.param(memberId)
			.query(Long.class)
			.single();
	}

	public int purchases(long memberId) {
		return this.jdbc.sql("SELECT COUNT(*) FROM purchase WHERE member_id = ?")
			.param(memberId)
			.query(Integer.class)
			.single();
	}

	/**
	 * 금요일 22:00 KST(13:00 UTC)에 공개되는 작품 1과 월요일 작품 2.
	 * 기본 현재 시각(12:00 UTC) 기준으로 1화(무료)와 2화(유료)는 공개, 3화(유료)는 1시간 뒤 공개다.
	 */
	public void fridaySeries() {
		series(1, "FRI");
		series(2, "MON");
		episode(1, 1, 1, 0, "2026-11-13T13:00:00Z");
		episode(2, 1, 2, 300, "2026-11-20T13:00:00Z");
		episode(3, 1, 3, 300, "2026-11-27T13:00:00Z");
	}

}
