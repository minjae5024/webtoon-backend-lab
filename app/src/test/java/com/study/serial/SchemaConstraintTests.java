package com.study.serial;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import javax.sql.DataSource;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 설계가 기대는 DB 제약이 실제 MySQL에서 동작하는지 확인한다.
 * 애플리케이션 방어가 뚫려도 DB가 막아야 하는 것들이다 (docs/design.md 6.3, 7.1, 6.2).
 */
class SchemaConstraintTests extends IntegrationTest {

	@Autowired
	DataSource dataSource;

	JdbcTemplate sql;

	@BeforeEach
	void setUpJdbcTemplate() {
		this.sql = new JdbcTemplate(this.dataSource);
	}

	@Test
	@DisplayName("마이그레이션이 설계한 테이블을 모두 만든다")
	void migrationCreatesAllDesignedTables() {
		List<String> tables = sql.queryForList(
				"SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() ORDER BY table_name",
				String.class);

		assertThat(tables).contains("member", "series", "episode", "subscription", "wallet", "wallet_ledger",
				"purchase", "idempotency_record", "episode_stat", "episode_view_bucket", "episode_like",
				"episode_comment", "notification", "outbox_event");
	}

	@Test
	@DisplayName("같은 회원이 같은 회차를 두 번 구매할 수 없다")
	void rejectsDuplicatePurchaseOfSameEpisode() {
		sql.update("INSERT INTO purchase (member_id, episode_id, price) VALUES (1, 10, 300)");

		assertThatThrownBy(() -> sql.update("INSERT INTO purchase (member_id, episode_id, price) VALUES (1, 10, 300)"))
			.isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	@DisplayName("지갑 잔액은 음수가 될 수 없다")
	void rejectsNegativeWalletBalance() {
		sql.update("INSERT INTO wallet (member_id, balance) VALUES (1, 100)");

		// MySQL의 CHECK 위반(오류 코드 3819, SQLSTATE HY000)은 Spring이 DataIntegrityViolationException으로
		// 바꿔 주지 않고 UncategorizedSQLException으로 올라온다. 구매 코드에서 이 오류를 구분할 때 주의한다.
		assertThatThrownBy(() -> sql.update("UPDATE wallet SET balance = balance - 101 WHERE member_id = 1"))
			.isInstanceOf(UncategorizedSQLException.class)
			.hasMessageContaining("ck_wallet_balance");

		assertThat(sql.queryForObject("SELECT balance FROM wallet WHERE member_id = 1", Long.class)).isEqualTo(100L);
	}

	@Test
	@DisplayName("같은 멱등키는 한 번만 기록된다")
	void rejectsDuplicateIdempotencyKey() {
		String statement = "INSERT INTO idempotency_record (member_id, idempotency_key, request_hash, status) VALUES (1, 'key-1', ?, 'IN_PROGRESS')";
		sql.update(statement, "a".repeat(64));

		assertThatThrownBy(() -> sql.update(statement, "a".repeat(64))).isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	@DisplayName("같은 알림은 한 번만 적재된다")
	void rejectsDuplicateNotification() {
		String statement = "INSERT INTO notification (member_id, episode_id, type) VALUES (1, 10, 'NEW_EPISODE')";
		sql.update(statement);

		assertThatThrownBy(() -> sql.update(statement)).isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	@DisplayName("같은 조회수 버킷은 한 번만 기록된다")
	void rejectsDuplicateViewBucket() {
		String statement = "INSERT INTO episode_view_bucket (bucket_start, episode_id, view_count) VALUES ('2026-11-23 10:00:00', 10, 5)";
		sql.update(statement);

		assertThatThrownBy(() -> sql.update(statement)).isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	@DisplayName("한 작품 안에서 회차 번호는 겹칠 수 없다")
	void rejectsDuplicateEpisodeNumberInSeries() {
		String statement = "INSERT INTO episode (series_id, episode_no, title, content_url, publish_at) VALUES (1, 1, '1화', '/c/1/1', '2026-11-23 14:00:00')";
		sql.update(statement);

		assertThatThrownBy(() -> sql.update(statement)).isInstanceOf(DuplicateKeyException.class);
	}

}
