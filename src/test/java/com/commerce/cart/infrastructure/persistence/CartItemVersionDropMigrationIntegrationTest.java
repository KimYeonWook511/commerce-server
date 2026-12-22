package com.commerce.cart.infrastructure.persistence;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 장바구니 상품의 버전 컬럼을 없애는 마이그레이션이 이미 담긴 장바구니를 바꾸지 않는지 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용하고 그 계정은 검증용 스키마를 따로 만들 권한이 없다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class CartItemVersionDropMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "25";
	private static final String VERSION_DROP = "26";
	private static final int OVER_LIMIT_ITEMS = 25;

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
		.withDatabaseName("migration_check_db")
		.withUsername("test")
		.withPassword("test");

	@DisplayName("상품이 25개인 장바구니와 수량 99인 상품이 있어도 적용되고 상품, 수량, 담은 때가 그대로다")
	@Test
	void migrate_whenCartsExist_keepsItemsQuantitiesAndCreatedAt() throws SQLException {
		// given
		migrateTo(VERSION_BEFORE);
		try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
			for (int i = 1; i <= OVER_LIMIT_ITEMS; i++) {
				statement.executeUpdate(insert(1, i, i, i));
			}
			statement.executeUpdate(insert(2, 1, 99, 30));
		}
		List<String> before = cartItems();
		assertThat(before).hasSize(OVER_LIMIT_ITEMS + 1);
		assertThat(hasVersionColumn()).isTrue();

		// when
		migrateTo(VERSION_DROP);

		// then
		assertThat(cartItems()).isEqualTo(before);
		assertThat(hasVersionColumn()).isFalse();
	}

	private static String insert(long memberId, long productId, int quantity, int minute) {
		return """
			INSERT INTO tbl_cart_item (member_id, product_id, quantity, version, created_at, updated_at)
			VALUES (%d, %d, %d, 3, '2026-12-01 10:%02d:00.123456', '2026-12-02 10:%02d:00.654321')
			""".formatted(memberId, productId, quantity, minute, minute);
	}

	private List<String> cartItems() throws SQLException {
		return rows("""
			SELECT CONCAT_WS('|', id, member_id, product_id, quantity, created_at, updated_at)
			FROM tbl_cart_item ORDER BY id
			""");
	}

	private boolean hasVersionColumn() throws SQLException {
		return !rows("""
			SELECT column_name FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_cart_item' AND column_name = 'version'
			""").isEmpty();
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

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
