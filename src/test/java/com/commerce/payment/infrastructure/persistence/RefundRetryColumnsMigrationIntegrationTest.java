package com.commerce.payment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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

import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;

/**
 * 환불 거절 사유·운영자 환불 시작 시각 컬럼과 목록 인덱스를 더하는 마이그레이션이 지금 스키마 위에서도, 빈
 * 데이터베이스에 처음부터 걸 때도 적용되고, 이미 운영자 환불 대상인 행의 마지막 답의 뜻을 까닭으로 채우는지 실제
 * 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class RefundRetryColumnsMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "19";
	private static final String VERSION_RETRY_COLUMNS = "20";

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

	@DisplayName("이미 운영자 환불 대상인 행은 결제사가 문서에 있는 오류 코드로 답한 까닭이면 마지막 답의 뜻이 채워지고, 환불 거절 사유와 운영자 환불 시작 시각은 비어 있으며 이유는 까닭에서 정해진다")
	@Test
	void migrate_whenManualReviewRowsExist_fillsPendingAnswerFromReviewCode() throws SQLException {
		migrateTo(VERSION_BEFORE);
		long deadline = insertRefund("MANUAL_REVIEW", "CANCEL_DEADLINE_EXPIRED", null);
		long notAllowed = insertRefund("MANUAL_REVIEW", "CANCEL_NOT_ALLOWED", null);
		long rejected = insertRefund("MANUAL_REVIEW", "PG_REFUND_REJECTED", null);
		long exceeded = insertRefund("MANUAL_REVIEW", "REFUNDABLE_AMOUNT_EXCEEDED", null);
		long overdue = insertRefund("MANUAL_REVIEW", "UNSETTLED_TOO_LONG", null);
		long mismatch = insertRefund("MANUAL_REVIEW", "PG_CANCEL_AMOUNT_MISMATCH", null);

		migrateTo(VERSION_RETRY_COLUMNS);

		assertThat(pendingAnswer(deadline)).isEqualTo("REJECTED");
		assertThat(pendingAnswer(notAllowed)).isEqualTo("REJECTED");
		assertThat(pendingAnswer(rejected)).isEqualTo("REJECTED");
		assertThat(pendingAnswer(exceeded)).isEqualTo("CLAIMED_CANCELED");
		assertThat(pendingAnswer(overdue)).isNull();
		assertThat(pendingAnswer(mismatch)).isNull();
		assertThat(count("SELECT COUNT(*) FROM tbl_refund WHERE reject_reason IS NOT NULL"
			+ " OR retry_started_at IS NOT NULL")).isZero();
		assertThat(reasonOf(deadline)).isEqualTo(RefundReviewReason.PG_REJECTED);
		assertThat(reasonOf(notAllowed)).isEqualTo(RefundReviewReason.PG_REJECTED);
		assertThat(reasonOf(rejected)).isEqualTo(RefundReviewReason.PG_REJECTED);
		assertThat(reasonOf(exceeded)).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(reasonOf(overdue)).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(reasonOf(mismatch)).isEqualTo(RefundReviewReason.NOT_COMPLETED);
	}

	@DisplayName("운영자 환불 대상이 아닌 행은 까닭이 남아 있어도 마지막 답의 뜻을 바꾸지 않는다")
	@Test
	void migrate_whenNotManualReview_leavesPendingAnswer() throws SQLException {
		migrateTo(VERSION_BEFORE);
		long succeeded = insertRefund("SUCCEEDED", "PG_REFUND_REJECTED", null);
		long unknown = insertRefund("UNKNOWN", null, "NO_ANSWER");
		long ready = insertRefund("READY", null, null);

		migrateTo(VERSION_RETRY_COLUMNS);

		assertThat(pendingAnswer(succeeded)).isNull();
		assertThat(pendingAnswer(unknown)).isEqualTo("NO_ANSWER");
		assertThat(pendingAnswer(ready)).isNull();
	}

	@DisplayName("빈 데이터베이스에 처음부터 모두 적용하면 같은 컬럼과 인덱스가 생긴다")
	@Test
	void migrate_whenAppliedOnEmptyDatabase_createsColumnsAndIndex() throws SQLException {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.load()
			.migrate();

		assertThat(columnType("reject_reason")).isEqualTo("varchar(255)");
		assertThat(columnType("retry_started_at")).isEqualTo("datetime(6)");
		assertThat(isNullable("reject_reason")).isTrue();
		assertThat(isNullable("retry_started_at")).isTrue();
		assertThat(indexColumns("idx_refund_status_created")).isEqualTo("status,created_at,id");
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	private long insertRefund(String status, String reviewCode, String pendingAnswer) throws SQLException {
		String sql = """
			INSERT INTO tbl_refund
			  (payment_id, refund_key, idempotency_key, requester, amount, reason,
			   pg_idempotency_key, status, review_code, pending_answer, last_requested_at,
			   attempt_seq, reconcile_count, created_at, updated_at, version)
			VALUES (?, ?, ?, 'SYSTEM', 10000, 'ORDER_CANCELED', ?, ?, ?, ?, NOW(6), 0, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			String refundKey = nextRefundKey();
			statement.setLong(1, nextRefundSeq);
			statement.setString(2, refundKey);
			statement.setString(3, "IDEM-" + nextRefundSeq);
			statement.setString(4, refundKey + "-0");
			statement.setString(5, status);
			statement.setString(6, reviewCode);
			statement.setString(7, pendingAnswer);
			statement.executeUpdate();

			try (ResultSet keys = statement.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	private String nextRefundKey() {
		return "RF-%032d".formatted(++nextRefundSeq);
	}

	private String pendingAnswer(long refundId) throws SQLException {
		return text("SELECT pending_answer FROM tbl_refund WHERE id = " + refundId);
	}

	/** 저장된 까닭에서 이유를 정하는 것이 이 마이그레이션 뒤의 읽기 방식이다 */
	private RefundReviewReason reasonOf(long refundId) throws SQLException {
		return RefundReviewCode.valueOf(text("SELECT review_code FROM tbl_refund WHERE id = " + refundId)).reason();
	}

	private String indexColumns(String indexName) throws SQLException {
		return text("""
			SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
			FROM information_schema.statistics
			WHERE table_schema = DATABASE() AND table_name = 'tbl_refund' AND index_name = '%s'
			""".formatted(indexName));
	}

	private String columnType(String column) throws SQLException {
		return text(columnQuery("column_type", column));
	}

	private boolean isNullable(String column) throws SQLException {
		return "YES".equals(text(columnQuery("is_nullable", column)));
	}

	private String columnQuery(String attribute, String column) {
		return """
			SELECT %s FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_refund' AND column_name = '%s'
			""".formatted(attribute, column);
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
