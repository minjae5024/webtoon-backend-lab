package com.study.serial.common.time;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * DB의 DATETIME 열과 앱의 시각 사이의 변환. DATETIME에는 시간대가 없으므로 UTC 벽시계 값(LocalDateTime)으로 읽고 쓴다는
 * 규칙을 이 클래스 한곳에 둔다. 시간대를 다루는 코드가 여러 곳에 흩어져 있으면 그중 하나만 서버 기본 시간대를 써도 시각이
 * 어긋난다.
 */
public final class DbTime {

	private DbTime() {
	}

	/** clock 기준 지금을 DB에 쓰는 UTC 시각으로 */
	public static LocalDateTime now(Clock clock) {
		return LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
	}

	public static LocalDateTime fromInstant(Instant instant) {
		return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	public static Instant toInstant(LocalDateTime utc) {
		return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
	}

	/**
	 * DATETIME 열을 UTC 시각으로 읽는다. 값이 없으면 null.
	 * <p>
	 * getTimestamp를 쓰지 않는다. 드라이버는 저장된 값을 접속 시간대(UTC)의 시점으로 만들고, Timestamp#toLocalDateTime은
	 * 그 시점을 JVM 기본 시간대로 다시 바꾼다. JVM이 UTC가 아니면(예: KST인 개발 PC) 9시간 어긋난다. LocalDateTime으로
	 * 받으면 저장된 값을 그대로 준다.
	 */
	public static LocalDateTime read(ResultSet rs, String column) throws SQLException {
		return rs.getObject(column, LocalDateTime.class);
	}

	public static Instant readInstant(ResultSet rs, String column) throws SQLException {
		return toInstant(read(rs, column));
	}

}
