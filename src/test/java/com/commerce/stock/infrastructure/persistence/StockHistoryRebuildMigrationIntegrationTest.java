package com.commerce.stock.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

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
 * 재고 변경 이력을 새 모양으로 다시 만드는 마이그레이션이 재고 수량을 바꾸지 않고, 재고 행이 없는 상품에만 0인 행을
 * 채우는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class StockHistoryRebuildMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "26";
	private static final String VERSION_REBUILD = "27";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	@BeforeEach
	void setUp() {
		flyway(VERSION_BEFORE).clean();
		flyway(VERSION_BEFORE).migrate();
	}

	@DisplayName("옛 이력은 없어지고 있던 재고 행의 수량·버전·때는 그대로다")
	@Test
	void migrate_whenOldHistoriesExist_dropsHistoriesAndKeepsStocks() throws SQLException {
		// given
		execute(product(1, false), product(2, false), stock(11, 1, 7, 3), stock(12, 2, 1_000_005, 0), """
			INSERT INTO tbl_stock_history (stock_id, admin_member_id, quantity_change, reason, created_at, updated_at)
			VALUES (11, 5, 7, 'INBOUND', NOW(6), NOW(6)), (12, 5, -2, 'ADMIN_ADJUSTMENT', NOW(6), NOW(6))
			""");
		List<String> before = stocks();
		assertThat(before).hasSize(2);

		// when
		flyway(VERSION_REBUILD).migrate();

		// then
		assertThat(rows("SELECT id FROM tbl_stock_history")).isEmpty();
		assertThat(stocks()).isEqualTo(before);
	}

	@DisplayName("재고 행이 없는 상품과 삭제한 상품에 수량 0, 버전 0인 행이 하나씩 생기고 있던 행은 그대로다")
	@Test
	void migrate_whenProductsHaveNoStock_fillsZeroStocksOnly() throws SQLException {
		// given
		execute(product(1, false), product(2, false), product(3, true), product(4, true),
			stock(11, 1, 7, 3), stock(14, 4, 9, 1));

		// when
		flyway(VERSION_REBUILD).migrate();

		// then
		assertThat(rows("SELECT CONCAT_WS('|', product_id, quantity, version) FROM tbl_stock ORDER BY product_id"))
			.containsExactly("1|7|3", "2|0|0", "3|0|0", "4|9|1");
	}

	private static String product(long id, boolean deleted) {
		return """
			INSERT INTO tbl_product (id, name, search_name, price, status, deleted_at, created_at, updated_at)
			VALUES (%d, 'product', 'product', 1000, 'ON_SALE', %s, NOW(6), NOW(6))
			""".formatted(id, deleted ? "NOW(6)" : "NULL");
	}

	private static String stock(long id, long productId, int quantity, int version) {
		return """
			INSERT INTO tbl_stock (id, product_id, quantity, version, created_at, updated_at)
			VALUES (%d, %d, %d, %d, '2026-12-01 10:00:00.123456', '2026-12-02 10:00:00.654321')
			""".formatted(id, productId, quantity, version);
	}

	private List<String> stocks() throws SQLException {
		return rows("""
			SELECT CONCAT_WS('|', id, product_id, quantity, version, created_at, updated_at)
			FROM tbl_stock ORDER BY id
			""");
	}

	private void execute(String... statements) throws SQLException {
		try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
			for (String sql : statements) {
				statement.executeUpdate(sql);
			}
		}
	}

	private List<String> rows(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement();
			 ResultSet resultSet = statement.executeQuery(sql)) {
			List<String> rows = new ArrayList<>();
			while (resultSet.next()) {
				rows.add(resultSet.getString(1));
			}
			return rows;
		}
	}

	private static Flyway flyway(String target) {
		return Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(target))
			.cleanDisabled(false)
			.load();
	}

	private static Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
