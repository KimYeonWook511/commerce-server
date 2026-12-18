package com.commerce.order.infrastructure.persistence;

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
 * 주문 경로와 진행 중 자리를 더하는 마이그레이션이 행이 있는 지금 스키마 위에서도, 빈 데이터베이스에 처음부터 걸 때도
 * 적용되는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class OrderSourceAndInProgressSlotMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "21";
	private static final String VERSION_SLOT = "22";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	@BeforeEach
	void dropEverything() {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.cleanDisabled(false)
			.load()
			.clean();
	}

	@DisplayName("행이 있는 지금 스키마에 적용하면 기존 주문은 모두 바로 주문이고, 회원마다 가장 최근 결제 전 주문만 진행 중 자리를 쥔다")
	@Test
	void migrate_whenAppliedOnSchemaWithRows_fillsSourceAndGivesSlotToLatestInitOrderPerMember() throws SQLException {
		migrateTo(VERSION_BEFORE);
		long olderInit = insertOrder(1L, "INIT");
		long latestInit = insertOrder(1L, "INIT");
		long paidAfterInit = insertOrder(1L, "PAID");
		long onlyPaid = insertOrder(2L, "PAID");
		long onlyCanceled = insertOrder(3L, "CANCELED");
		long otherMembersInit = insertOrder(4L, "INIT");

		migrateTo(VERSION_SLOT);

		assertThat(count("SELECT COUNT(*) FROM tbl_order WHERE order_source = 'DIRECT'")).isEqualTo(6);
		assertThat(slotOf(olderInit)).isNull();
		assertThat(slotOf(latestInit)).isEqualTo("1");
		assertThat(slotOf(paidAfterInit)).isNull();
		assertThat(slotOf(onlyPaid)).isNull();
		assertThat(slotOf(onlyCanceled)).isNull();
		assertThat(slotOf(otherMembersInit)).isEqualTo("4");
	}

	@DisplayName("적용 뒤 주문 경로는 기본값이 없어 빠뜨리면 거절되고, 같은 회원이 진행 중 자리를 둘 쥘 수 없다")
	@Test
	void migrate_thenSourceHasNoDefaultAndSlotIsUniquePerMember() throws SQLException {
		migrateTo(VERSION_SLOT);

		assertThat(text("""
			SELECT CONCAT_WS('|', column_type, is_nullable, IFNULL(column_default, '<none>'))
			FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_order' AND column_name = 'order_source'
			""")).isEqualTo("varchar(255)|NO|<none>");
		assertThatThrownBy(() -> execute("""
			INSERT INTO tbl_order (member_id, status, total_price, created_at, updated_at)
			VALUES (1, 'INIT', 10000, NOW(6), NOW(6))
			""")).isInstanceOf(SQLException.class).hasMessageContaining("order_source");

		insertOrderWithSlot(1L);
		insertOrder(1L, "PAID");
		insertOrder(1L, "PAID");
		assertThatThrownBy(() -> insertOrderWithSlot(1L))
			.isInstanceOf(SQLIntegrityConstraintViolationException.class)
			.hasMessageContaining("uk_order_in_progress_member");
	}

	@DisplayName("빈 데이터베이스에 처음부터 모두 적용해도 주문 경로와 진행 중 자리 컬럼, 자리의 유일 제약이 있다")
	@Test
	void migrate_whenAppliedOnEmptyDatabase_createsColumnsAndUniqueSlot() throws SQLException {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.load()
			.migrate();

		assertThat(count("""
			SELECT COUNT(*) FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_order'
			  AND column_name IN ('order_source', 'in_progress_member_id')
			""")).isEqualTo(2);
		assertThat(text("""
			SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
			FROM information_schema.statistics
			WHERE table_schema = DATABASE() AND table_name = 'tbl_order'
			  AND index_name = 'uk_order_in_progress_member' AND non_unique = 0
			""")).isEqualTo("in_progress_member_id");
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	/** 마이그레이션 전 스키마에도 맞게 주문 경로 없이 넣는다. 적용 뒤에 넣으면 주문 경로를 함께 싣는다 */
	private long insertOrder(long memberId, String status) throws SQLException {
		boolean hasSource = count("""
			SELECT COUNT(*) FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_order' AND column_name = 'order_source'
			""") == 1;
		String sql = hasSource
			? "INSERT INTO tbl_order (member_id, status, total_price, order_source, created_at, updated_at)"
			+ " VALUES (?, ?, 10000, 'DIRECT', NOW(6), NOW(6))"
			: "INSERT INTO tbl_order (member_id, status, total_price, created_at, updated_at)"
			+ " VALUES (?, ?, 10000, NOW(6), NOW(6))";
		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			statement.setLong(1, memberId);
			statement.setString(2, status);
			statement.executeUpdate();
			try (ResultSet keys = statement.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	private void insertOrderWithSlot(long memberId) throws SQLException {
		execute("""
			INSERT INTO tbl_order
			  (member_id, status, total_price, order_source, in_progress_member_id, created_at, updated_at)
			VALUES (%d, 'INIT', 10000, 'CART', %d, NOW(6), NOW(6))
			""".formatted(memberId, memberId));
	}

	private String slotOf(long orderId) throws SQLException {
		return text("SELECT in_progress_member_id FROM tbl_order WHERE id = " + orderId);
	}

	private void execute(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement()) {
			statement.executeUpdate(sql);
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

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
