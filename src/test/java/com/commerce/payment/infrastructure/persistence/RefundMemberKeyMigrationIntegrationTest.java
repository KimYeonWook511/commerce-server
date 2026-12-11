package com.commerce.payment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 환불의 회원 번호와 회원 단위 취소 멱등 키 제약을 더하는 마이그레이션이 지금 스키마 위에서도, 빈 데이터베이스에
 * 처음부터 걸 때도 적용되는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class RefundMemberKeyMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "18";
	private static final String VERSION_MEMBER_KEY = "19";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	private int nextRefundSeq = 0;

	@BeforeEach
	void dropEverything() {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.cleanDisabled(false)
			.load()
			.clean();
	}

	@DisplayName("지금 스키마에 환불 행이 있어도 적용되고, 기존 행은 회원 번호가 비고 새 컬럼은 기본값을 받는다")
	@Test
	void migrate_whenAppliedOnCurrentSchemaWithRefund_keepsRowsAndAddsColumns() throws SQLException {
		migrateTo(VERSION_BEFORE);
		long existing = insertRefundBeforeMigration(100L, "MEMBER", "IDEM-existing");

		migrateTo(VERSION_MEMBER_KEY);

		assertThat(count("SELECT COUNT(*) FROM tbl_refund WHERE id = " + existing
			+ " AND member_id IS NULL AND pending_answer IS NULL AND completion_notify_at IS NULL"
			+ " AND pg_duplicate_cancel = FALSE AND pg_duplicate_detail IS NULL")).isEqualTo(1);
		assertThat(columnDefault("tbl_order_item_cancellation", "items_selected")).isEqualTo("1");
		assertThat(isNullable("tbl_order_item_cancellation", "items_selected")).isFalse();
		assertThat(uniqueIndexColumns("uk_refund_member_idempotency")).isEqualTo("member_id,idempotency_key");
	}

	@DisplayName("빈 데이터베이스에 처음부터 모두 적용하면 같은 컬럼과 제약이 생긴다")
	@Test
	void migrate_whenAppliedOnEmptyDatabase_createsColumnsAndConstraint() throws SQLException {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.load()
			.migrate();

		assertThat(uniqueIndexColumns("uk_refund_member_idempotency")).isEqualTo("member_id,idempotency_key");
		assertThat(uniqueIndexColumns("uk_refund_payment_idempotency"))
			.isEqualTo("payment_id,requester,idempotency_key");
		assertThat(isNullable("tbl_refund", "member_id")).isTrue();
		assertThat(isNullable("tbl_order_item_cancellation", "items_selected")).isFalse();
	}

	@DisplayName("적용 뒤 같은 회원의 같은 취소 멱등 키는 결제가 달라도 막히고, 회원 번호가 빈 시스템 환불은 서로 막지 않는다")
	@Test
	void migrate_thenMemberKeyIsUniqueAndSystemRefundsAreNot() throws SQLException {
		migrateTo(VERSION_MEMBER_KEY);

		insertRefund(1L, 900L, "MEMBER", "IDEM-member");
		assertThatThrownBy(() -> insertRefund(2L, 900L, "MEMBER", "IDEM-member"))
			.isInstanceOf(SQLIntegrityConstraintViolationException.class)
			.hasMessageContaining("uk_refund_member_idempotency");

		insertRefund(3L, null, "SYSTEM", "ORDER_NOT_INIT");
		insertRefund(4L, null, "SYSTEM", "ORDER_NOT_INIT");
		assertThat(count("SELECT COUNT(*) FROM tbl_refund WHERE requester = 'SYSTEM'")).isEqualTo(2);
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	private long insertRefundBeforeMigration(long paymentId, String requester, String idempotencyKey)
		throws SQLException {
		String sql = """
			INSERT INTO tbl_refund
			  (payment_id, refund_key, idempotency_key, requester, amount, reason,
			   pg_idempotency_key, status, attempt_seq, reconcile_count,
			   created_at, updated_at, version)
			VALUES (?, ?, ?, ?, 10000, 'ORDER_CANCELED', ?, 'READY', 0, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			String refundKey = nextRefundKey();
			statement.setLong(1, paymentId);
			statement.setString(2, refundKey);
			statement.setString(3, idempotencyKey);
			statement.setString(4, requester);
			statement.setString(5, refundKey + "-0");
			statement.executeUpdate();

			try (ResultSet keys = statement.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	private void insertRefund(long paymentId, Long memberId, String requester, String idempotencyKey)
		throws SQLException {
		String sql = """
			INSERT INTO tbl_refund
			  (payment_id, member_id, refund_key, idempotency_key, requester, amount, reason,
			   pg_idempotency_key, status, attempt_seq, reconcile_count,
			   created_at, updated_at, version)
			VALUES (?, ?, ?, ?, ?, 10000, 'ORDER_CANCELED', ?, 'READY', 0, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql)) {
			String refundKey = nextRefundKey();
			statement.setLong(1, paymentId);
			statement.setObject(2, memberId);
			statement.setString(3, refundKey);
			statement.setString(4, idempotencyKey);
			statement.setString(5, requester);
			statement.setString(6, refundKey + "-0");
			statement.executeUpdate();
		}
	}

	private String nextRefundKey() {
		return "RF-%032d".formatted(++nextRefundSeq);
	}

	private String uniqueIndexColumns(String indexName) throws SQLException {
		return text("""
			SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
			FROM information_schema.statistics
			WHERE table_schema = DATABASE() AND table_name = 'tbl_refund'
			  AND index_name = '%s' AND non_unique = 0
			""".formatted(indexName));
	}

	private String columnDefault(String table, String column) throws SQLException {
		return text(columnQuery("column_default", table, column));
	}

	private boolean isNullable(String table, String column) throws SQLException {
		return "YES".equals(text(columnQuery("is_nullable", table, column)));
	}

	private String columnQuery(String attribute, String table, String column) {
		return """
			SELECT %s FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = '%s' AND column_name = '%s'
			""".formatted(attribute, table, column);
	}

	private long count(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement();
			 ResultSet rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getLong(1);
		}
	}

	private String text(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement();
			 ResultSet rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getString(1);
		}
	}

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
