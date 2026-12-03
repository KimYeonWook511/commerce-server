package com.commerce.payment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 결제를 토스페이먼츠 하나로 옮기는 마이그레이션이 네이버페이 행을 지우고 남은 결제의 값을 새 이름의 컬럼에 그대로
 * 옮기는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class PaymentTossSwitchMigrationIntegrationTest {

	private static final String VERSION_BEFORE_SWITCH = "17";
	private static final String VERSION_SWITCH = "18";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	@BeforeEach
	void migrateToStateBeforeSwitch() {
		dropEverything();
		migrateTo(VERSION_BEFORE_SWITCH);
	}

	@DisplayName("네이버페이 결제와 딸린 환불·호출 기록이 상태와 상관없이 지워지고 토스 결제의 결제 키는 새 컬럼에 그대로 남는다")
	@Test
	void migrate_whenNaverPayAndTossRowsExist_removesNaverPayAndKeepsTossValues() throws SQLException {
		// Given — 네이버페이 결제는 상태를 섞어 넣는다. 완료된 것과, 접수만 된 환불이 딸린 중단된 것이다.
		long naverSucceeded = insertPayment(1L, "naver-succeeded", "NAVERPAY", "SUCCEEDED", "naver-pg-1", null);
		insertRefund(naverSucceeded, "naver-succeeded", "SUCCEEDED", "ORDER_CANCELED");
		insertCallLog(naverSucceeded, "naver-succeeded");
		long naverExpired = insertPayment(2L, "naver-expired", "NAVERPAY", "EXPIRED", null, "SESSION_TIMEOUT");
		insertRefund(naverExpired, "naver-expired", "READY", "ORDER_NOT_PAYABLE");
		insertCallLog(naverExpired, "naver-expired");

		long tossSucceeded = insertPayment(3L, "toss-succeeded", "TOSSPAYMENTS", "SUCCEEDED", "tgen_toss_1", null);
		insertRefund(tossSucceeded, "toss-succeeded", "READY", "ORDER_CANCELED");
		insertCallLog(tossSucceeded, "toss-succeeded");
		long tossRejected = insertPayment(4L, "toss-rejected", "TOSSPAYMENTS", "REJECTED", "tgen_toss_2",
			"ORDER_NOT_PAYABLE");
		insertRefund(tossRejected, "toss-rejected", "READY", "ORDER_NOT_PAYABLE");

		// When
		migrateTo(VERSION_SWITCH);

		// Then
		assertThat(count("SELECT COUNT(*) FROM tbl_payment WHERE id IN (" + naverSucceeded + ", " + naverExpired + ")"))
			.isZero();
		assertThat(count("SELECT COUNT(*) FROM tbl_refund WHERE payment_id IN (" + naverSucceeded + ", "
			+ naverExpired + ")")).isZero();
		assertThat(count("SELECT COUNT(*) FROM tbl_pg_call_log WHERE payment_id IN (" + naverSucceeded + ", "
			+ naverExpired + ")")).isZero();

		assertThat(text("SELECT pg_payment_key FROM tbl_payment WHERE id = " + tossSucceeded)).isEqualTo("tgen_toss_1");
		assertThat(text("SELECT payment_number FROM tbl_payment WHERE id = " + tossSucceeded))
			.isEqualTo("PK-toss-succeeded");
		assertThat(count("SELECT COUNT(*) FROM tbl_refund WHERE payment_id = " + tossSucceeded)).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM tbl_pg_call_log WHERE payment_id = " + tossSucceeded)).isEqualTo(1);

		// 받아들이지 않음의 종결 코드와 그 환불 사유가 결제 API 오류 코드와 겹치지 않는 이름으로 옮겨진다.
		assertThat(text("SELECT close_code FROM tbl_payment WHERE id = " + tossRejected)).isEqualTo("ORDER_NOT_INIT");
		assertThat(text("SELECT reason FROM tbl_refund WHERE payment_id = " + tossRejected)).isEqualTo("ORDER_NOT_INIT");
		assertThat(text("SELECT pg_payment_key FROM tbl_payment WHERE id = " + tossRejected)).isEqualTo("tgen_toss_2");

		assertThat(count("SELECT COUNT(*) FROM tbl_payment WHERE failure_reason IS NULL"
			+ " AND rejected_without_reason = FALSE")).isEqualTo(2);
	}

	@DisplayName("마이그레이션 뒤 결제 키 컬럼이 200자 값을 잘리지 않고 받는다")
	@Test
	void migrate_thenPgPaymentKeyHoldsTwoHundredCharacters() throws SQLException {
		long payment = insertPayment(5L, "toss-long", "TOSSPAYMENTS", "IN_PROGRESS", "tgen_short", null);

		migrateTo(VERSION_SWITCH);
		String longKey = "k".repeat(200);
		execute("UPDATE tbl_payment SET pg_payment_key = '" + longKey + "' WHERE id = " + payment);

		assertThat(text("SELECT pg_payment_key FROM tbl_payment WHERE id = " + payment)).isEqualTo(longKey);
	}

	@DisplayName("지운 종결 코드가 남은 토스 결제가 있으면 마이그레이션이 실패한다")
	@Test
	void migrate_whenRemovedCloseCodeRemains_fails() throws SQLException {
		insertPayment(6L, "toss-session-timeout", "TOSSPAYMENTS", "EXPIRED", null, "SESSION_TIMEOUT");

		assertThatThrownBy(() -> migrateTo(VERSION_SWITCH)).isInstanceOf(FlywayException.class);
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	/** 앞 테스트가 남긴 스키마·데이터를 지워, 매번 빈 데이터베이스에서 같은 지점까지 다시 적용한다 */
	private void dropEverything() {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.cleanDisabled(false)
			.load()
			.clean();
	}

	private long insertPayment(long orderId, String suffix, String pg, String status, String pgPaymentId,
		String closeCode) throws SQLException {
		String sql = """
			INSERT INTO tbl_payment
			  (order_id, member_id, payment_key, idempotency_key, pg_payment_id, amount, approved_amount,
			   refund_opened_amount, refund_succeeded_amount, pg, status, close_code, attempt_seq,
			   reconcile_count, created_at, updated_at, version)
			VALUES (?, ?, ?, ?, ?, 10000, 10000, 0, 0, ?, ?, ?, 1, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			statement.setLong(1, orderId);
			statement.setLong(2, 900L);
			statement.setString(3, "PK-" + suffix);
			statement.setString(4, "IDEM-" + suffix);
			statement.setString(5, pgPaymentId);
			statement.setString(6, pg);
			statement.setString(7, status);
			statement.setString(8, closeCode);
			statement.executeUpdate();

			try (ResultSet keys = statement.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	private void insertRefund(long paymentId, String suffix, String status, String reason) throws SQLException {
		String sql = """
			INSERT INTO tbl_refund
			  (payment_id, refund_key, idempotency_key, requester, amount, reason,
			   pg_idempotency_key, status, attempt_seq, reconcile_count,
			   created_at, updated_at, version)
			VALUES (?, ?, ?, 'SYSTEM', 10000, ?, ?, ?, 0, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setLong(1, paymentId);
			statement.setString(2, "RF-" + suffix);
			statement.setString(3, "IDEM-" + suffix);
			statement.setString(4, reason);
			statement.setString(5, "RF-" + suffix + "-0");
			statement.setString(6, status);
			statement.executeUpdate();
		}
	}

	private void insertCallLog(long paymentId, String suffix) throws SQLException {
		String sql = """
			INSERT INTO tbl_pg_call_log
			  (payment_id, call_type, pg_idempotency_key, requested_at, created_at, updated_at)
			VALUES (?, 'APPROVE', ?, NOW(6), NOW(6), NOW(6))
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setLong(1, paymentId);
			statement.setString(2, "PK-" + suffix);
			statement.executeUpdate();
		}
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

	private void execute(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement()) {
			statement.executeUpdate(sql);
		}
	}

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
