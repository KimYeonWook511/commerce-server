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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * 주문·결제·환불의 멱등 키 컬럼을 바이트 그대로 비교하게 바꾸는 마이그레이션이 행이 있는 지금 스키마 위에서도, 빈
 * 데이터베이스에 처음부터 걸 때도 적용되는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class IdempotencyKeyCollationMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "20";
	private static final String VERSION_BINARY_KEYS = "21";
	private static final String BINARY_COLLATION = "utf8mb4_0900_bin";
	private static final List<String> KEY_TABLES = List.of("tbl_order", "tbl_payment", "tbl_refund");
	private static final Map<String, String> KEY_UNIQUE_INDEXES = Map.of(
		"uk_order_member_idempotency", "tbl_order",
		"uk_payment_member_idempotency", "tbl_payment",
		"uk_refund_payment_idempotency", "tbl_refund",
		"uk_refund_member_idempotency", "tbl_refund");

	private static final long MEMBER_ID = 7L;
	private static final String KEY = "abcDEF";
	private static final String CASE_ONLY_DIFFERENT_KEY = "abcdef";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	private int nextSeq = 0;

	@BeforeEach
	void dropEverything() {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.cleanDisabled(false)
			.load()
			.clean();
	}

	@DisplayName("행이 있는 지금 스키마에 적용하면 행과 키 값이 남고, 세 컬럼만 바이트 비교로 바뀌며 타입·NULL 허용·기본값과 유일 제약 구성은 그대로다")
	@Test
	void migrate_whenAppliedOnSchemaWithRows_keepsRowsAndChangesOnlyCollation() throws SQLException {
		migrateTo(VERSION_BEFORE);
		long order = insertOrder(MEMBER_ID, KEY);
		long orderWithoutKey = insertOrder(MEMBER_ID, null);
		long payment = insertPayment(MEMBER_ID, KEY);
		long refund = insertMemberRefund(100L, MEMBER_ID, KEY);
		Map<String, String> definitionsBefore = keyColumnDefinitions();
		Map<String, String> indexesBefore = keyUniqueIndexColumns();

		migrateTo(VERSION_BINARY_KEYS);

		assertThat(keyOf("tbl_order", order)).isEqualTo(KEY);
		assertThat(keyOf("tbl_order", orderWithoutKey)).isNull();
		assertThat(keyOf("tbl_payment", payment)).isEqualTo(KEY);
		assertThat(keyOf("tbl_refund", refund)).isEqualTo(KEY);
		for (String table : KEY_TABLES) {
			assertThat(keyCollation(table)).as(table).isEqualTo(BINARY_COLLATION);
		}
		assertThat(keyColumnDefinitions()).isEqualTo(definitionsBefore);
		assertThat(keyUniqueIndexColumns()).isEqualTo(indexesBefore);
	}

	@DisplayName("적용 뒤 같은 회원의 대소문자만 다른 키 행은 세 테이블 모두 들어가고 같은 키 행은 회원 멱등 키 유일 제약으로 거절된다")
	@Test
	void migrate_thenCaseOnlyDifferentKeyIsAcceptedAndSameKeyIsRejected() throws SQLException {
		migrateTo(VERSION_BEFORE);
		insertOrder(MEMBER_ID, KEY);
		insertPayment(MEMBER_ID, KEY);
		insertMemberRefund(100L, MEMBER_ID, KEY);

		migrateTo(VERSION_BINARY_KEYS);

		insertOrder(MEMBER_ID, CASE_ONLY_DIFFERENT_KEY);
		insertPayment(MEMBER_ID, CASE_ONLY_DIFFERENT_KEY);
		insertMemberRefund(100L, MEMBER_ID, CASE_ONLY_DIFFERENT_KEY);
		assertThatThrownBy(() -> insertOrder(MEMBER_ID, KEY))
			.isInstanceOf(SQLIntegrityConstraintViolationException.class)
			.hasMessageContaining("uk_order_member_idempotency");
		assertThatThrownBy(() -> insertPayment(MEMBER_ID, KEY))
			.isInstanceOf(SQLIntegrityConstraintViolationException.class)
			.hasMessageContaining("uk_payment_member_idempotency");
		assertThatThrownBy(() -> insertMemberRefund(200L, MEMBER_ID, KEY))
			.isInstanceOf(SQLIntegrityConstraintViolationException.class)
			.hasMessageContaining("uk_refund_member_idempotency");
		for (String table : KEY_TABLES) {
			assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE member_id = " + MEMBER_ID)).as(table)
				.isEqualTo(2);
		}
	}

	@DisplayName("빈 데이터베이스에 처음부터 모두 적용해도 세 컬럼이 바이트 비교이고 멱등 키 유일 제약이 있다")
	@Test
	void migrate_whenAppliedOnEmptyDatabase_createsBinaryKeyColumns() throws SQLException {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.load()
			.migrate();

		for (String table : KEY_TABLES) {
			assertThat(keyCollation(table)).as(table).isEqualTo(BINARY_COLLATION);
		}
		assertThat(keyUniqueIndexColumns()).containsExactlyInAnyOrderEntriesOf(Map.of(
			"uk_order_member_idempotency", "member_id,idempotency_key",
			"uk_payment_member_idempotency", "member_id,idempotency_key",
			"uk_refund_payment_idempotency", "payment_id,requester,idempotency_key",
			"uk_refund_member_idempotency", "member_id,idempotency_key"));
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	private long insertOrder(long memberId, String idempotencyKey) throws SQLException {
		String sql = """
			INSERT INTO tbl_order
			  (member_id, idempotency_key, status, total_price, created_at, updated_at)
			VALUES (?, ?, 'INIT', 10000, NOW(6), NOW(6))
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			statement.setLong(1, memberId);
			statement.setString(2, idempotencyKey);
			return executeAndReturnId(statement);
		}
	}

	private long insertPayment(long memberId, String idempotencyKey) throws SQLException {
		String sql = """
			INSERT INTO tbl_payment
			  (order_id, member_id, payment_number, idempotency_key, amount, pg, status,
			   created_at, updated_at, version)
			VALUES (?, ?, ?, ?, 10000, 'TOSSPAYMENTS', 'FAILED', NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			int seq = ++nextSeq;
			statement.setLong(1, seq);
			statement.setLong(2, memberId);
			statement.setString(3, "PAY-%032d".formatted(seq));
			statement.setString(4, idempotencyKey);
			return executeAndReturnId(statement);
		}
	}

	private long insertMemberRefund(long paymentId, long memberId, String idempotencyKey) throws SQLException {
		String sql = """
			INSERT INTO tbl_refund
			  (payment_id, member_id, refund_key, idempotency_key, requester, amount, reason,
			   pg_idempotency_key, status, attempt_seq, reconcile_count,
			   created_at, updated_at, version)
			VALUES (?, ?, ?, ?, 'MEMBER', 10000, 'ORDER_CANCELED', ?, 'READY', 0, 0, NOW(6), NOW(6), 0)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			String refundKey = "RF-%032d".formatted(++nextSeq);
			statement.setLong(1, paymentId);
			statement.setLong(2, memberId);
			statement.setString(3, refundKey);
			statement.setString(4, idempotencyKey);
			statement.setString(5, refundKey + "-0");
			return executeAndReturnId(statement);
		}
	}

	private long executeAndReturnId(PreparedStatement statement) throws SQLException {
		statement.executeUpdate();
		try (ResultSet keys = statement.getGeneratedKeys()) {
			keys.next();
			return keys.getLong(1);
		}
	}

	private String keyOf(String table, long id) throws SQLException {
		return text("SELECT idempotency_key FROM " + table + " WHERE id = " + id);
	}

	private String keyCollation(String table) throws SQLException {
		return text("""
			SELECT collation_name FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = '%s' AND column_name = 'idempotency_key'
			""".formatted(table));
	}

	private Map<String, String> keyColumnDefinitions() throws SQLException {
		Map<String, String> definitions = new LinkedHashMap<>();
		for (String table : KEY_TABLES) {
			definitions.put(table, text("""
				SELECT CONCAT_WS('|', column_type, is_nullable, IFNULL(column_default, '<none>'))
				FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = '%s' AND column_name = 'idempotency_key'
				""".formatted(table)));
		}
		return definitions;
	}

	private Map<String, String> keyUniqueIndexColumns() throws SQLException {
		Map<String, String> indexes = new LinkedHashMap<>();
		for (Map.Entry<String, String> index : KEY_UNIQUE_INDEXES.entrySet()) {
			indexes.put(index.getKey(), text("""
				SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
				FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = '%s'
				  AND index_name = '%s' AND non_unique = 0
				""".formatted(index.getValue(), index.getKey())));
		}
		return indexes;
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
