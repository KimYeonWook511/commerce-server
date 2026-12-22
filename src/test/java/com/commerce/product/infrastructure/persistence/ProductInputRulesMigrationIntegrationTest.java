package com.commerce.product.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;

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
 * 입력 제약이 생기기 전에 등록한 상품을 그 제약에 맞추는 마이그레이션을 실제 데이터베이스로 확인한다.
 *
 * <p>마이그레이션 직전 상태에 행을 심어야 하는데, 다른 통합 테스트가 함께 쓰는 컨테이너는 첫 컨텍스트에서 최신까지
 * 적용한다. 그래서 이 확인만 컨테이너를 따로 띄운다.
 */
@Tag("docker")
@Testcontainers
class ProductInputRulesMigrationIntegrationTest {

	private static final String VERSION_BEFORE = "24";
	private static final String VERSION_ALIGNED = "25";
	private static final String EMOJI = "\uD83D\uDE00";
	private static final LocalDateTime SEEDED_AT = LocalDateTime.of(2026, 1, 1, 0, 0);
	private static final LocalDateTime DELETED_AT = LocalDateTime.of(2026, 2, 1, 0, 0);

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

	@DisplayName("앞뒤 공백·값이 없음·사진 주소 형식·글자 수를 어긴 기존 상품은 삭제한 상품까지 고치고, 검색용 이름을 채운다")
	@Test
	void migrate_fixesRepairableValuesOnAllProducts() throws SQLException {
		migrateTo(VERSION_BEFORE);
		widenColumnsBeyondPreviousLimits();
		long untrimmed = insertProduct("  셔츠 A  ", 1000, "  설명  ", "  https://example.com/a.png  ", null);
		long longNameWithSpaceAtCut = insertProduct("a".repeat(49) + " " + "bbbb", 1000, null, null, null);
		long longName = insertProduct("N".repeat(60), 1000, null, null, null);
		long blankValues = insertProduct("blank", 1000, "   ", "   ", null);
		long emptyValues = insertProduct("empty", 1000, "", "", null);
		long httpUrl = insertProduct("http", 1000, null, "http://example.com/a.png", null);
		long upperCaseScheme = insertProduct("upper", 1000, null, "HTTPS://example.com/a.png", null);
		long tooLongUrl = insertProduct("long-url", 1000, null, "https://" + "u".repeat(600), null);
		String maxUrl = "https://" + "u".repeat(492);
		long maxLengthUrl = insertProduct("max-url", 1000, null, maxUrl, null);
		long descriptionOnlySpacesAfterCut = insertProduct("cut-desc", 1000, " ".repeat(2_000) + "tail", null, null);
		long longDescription = insertProduct("long-desc", 1000, "d".repeat(2_100), null, null);
		long minPrice = insertProduct("min", 1, null, null, null);
		long maxPrice = insertProduct("max", 10_000_000, null, null, null);
		long mixedCase = insertProduct("ΩMEGA Café ＡBC", 1000, null, null, null);
		long alreadyDeleted = insertProduct("  Deleted Name  ", 0, "   ", " ftp://example.com ", DELETED_AT);

		migrateTo(VERSION_ALIGNED);

		assertRow(untrimmed, "셔츠 A", "셔츠 a", "  설명  ", "https://example.com/a.png", false);
		assertRow(longNameWithSpaceAtCut, "a".repeat(49), "a".repeat(49), null, null, false);
		assertRow(longName, "N".repeat(50), "n".repeat(50), null, null, false);
		assertRow(blankValues, "blank", "blank", null, null, false);
		assertRow(emptyValues, "empty", "empty", null, null, false);
		assertRow(httpUrl, "http", "http", null, null, false);
		assertRow(upperCaseScheme, "upper", "upper", null, null, false);
		assertRow(tooLongUrl, "long-url", "long-url", null, null, false);
		assertRow(maxLengthUrl, "max-url", "max-url", null, maxUrl, false);
		assertRow(descriptionOnlySpacesAfterCut, "cut-desc", "cut-desc", null, null, false);
		assertRow(longDescription, "long-desc", "long-desc", "d".repeat(2_000), null, false);
		assertRow(minPrice, "min", "min", null, null, false);
		assertRow(maxPrice, "max", "max", null, null, false);
		assertRow(mixedCase, "ΩMEGA Café ＡBC", "Ωmega café Ａbc", null, null, false);

		assertRow(alreadyDeleted, "Deleted Name", "deleted name", null, null, true);
		assertThat(deletedAt(alreadyDeleted)).isEqualTo(DELETED_AT);
		assertThat(price(alreadyDeleted)).isZero();
	}

	@DisplayName("가격이 범위 밖이거나 이름이 비거나 잘라도 글자 수를 넘는 상품은 가격과 이름을 그대로 두고 삭제한 상품이 된다")
	@Test
	void migrate_hidesUnrepairableProductsWithoutChangingPrice() throws SQLException {
		migrateTo(VERSION_BEFORE);
		widenColumnsBeyondPreviousLimits();
		long zeroPrice = insertProduct("zero", 0, null, null, null);
		long overPrice = insertProduct("over", 10_000_001, null, null, null);
		long overPriceWithLongName = insertProduct("  " + "X".repeat(60) + "  ", 20_000_000, null, null, null);
		long blankName = insertProduct("   ", 1000, null, null, null);
		long emojiNameOverAfterCut = insertProduct("a".repeat(49) + EMOJI + EMOJI, 1000, null, null, null);
		long emojiNameWithinCodePoints = insertProduct(EMOJI.repeat(30), 1000, null, null, null);
		long emojiDescriptionOverAfterCut = insertProduct(
			"emoji-desc", 1000, "d".repeat(1_999) + EMOJI + EMOJI, null, null);

		migrateTo(VERSION_ALIGNED);

		assertHidden(zeroPrice, "zero", 0);
		assertHidden(overPrice, "over", 10_000_001);
		assertHidden(overPriceWithLongName, "X".repeat(50), 20_000_000);
		assertHidden(blankName, "", 1000);
		assertHidden(emojiNameOverAfterCut, "a".repeat(49) + EMOJI, 1000);
		assertHidden(emojiNameWithinCodePoints, EMOJI.repeat(30), 1000);
		assertHidden(emojiDescriptionOverAfterCut, "emoji-desc", 1000);
		assertThat(text("SELECT description FROM tbl_product WHERE id = " + emojiDescriptionOverAfterCut))
			.isEqualTo("d".repeat(1_999) + EMOJI);
	}

	@DisplayName("빈 데이터베이스에 처음부터 적용하면 컬럼 길이가 글자 수 상한에 맞고 검색용 이름은 바이트로 비교하는 필수 컬럼이다")
	@Test
	void migrate_whenAppliedOnEmptyDatabase_definesColumns() throws SQLException {
		migrateTo(VERSION_ALIGNED);

		assertThat(columnText("character_maximum_length", "name")).isEqualTo("50");
		assertThat(columnText("character_maximum_length", "search_name")).isEqualTo("50");
		assertThat(columnText("collation_name", "search_name")).isEqualTo("utf8mb4_bin");
		assertThat(columnText("is_nullable", "search_name")).isEqualTo("NO");
		assertThat(columnText("character_maximum_length", "description")).isEqualTo("2000");
		assertThat(columnText("character_maximum_length", "image_url")).isEqualTo("500");
	}

	private void migrateTo(String version) {
		Flyway.configure()
			.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
			.target(MigrationVersion.fromVersion(version))
			.load()
			.migrate();
	}

	/**
	 * 직전 스키마의 설명·사진 주소 컬럼은 255자라 2,000자·500자를 넘는 값을 담지 못한다. 그 값을 자르고 비우는 단계까지
	 * 확인하려고 이 컨테이너에서만 컬럼을 넓혀 둔다.
	 */
	private void widenColumnsBeyondPreviousLimits() throws SQLException {
		execute("ALTER TABLE tbl_product MODIFY COLUMN description varchar(3000) DEFAULT NULL,"
			+ " MODIFY COLUMN image_url varchar(1000) DEFAULT NULL");
	}

	private long insertProduct(String name, int price, String description, String imageUrl, LocalDateTime deletedAt)
		throws SQLException {
		String sql = """
			INSERT INTO tbl_product (name, description, image_url, price, status, created_at, updated_at, deleted_at)
			VALUES (?, ?, ?, ?, 'ON_SALE', ?, ?, ?)
			""";

		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			statement.setString(1, name);
			statement.setString(2, description);
			statement.setString(3, imageUrl);
			statement.setInt(4, price);
			statement.setTimestamp(5, Timestamp.valueOf(SEEDED_AT));
			statement.setTimestamp(6, Timestamp.valueOf(SEEDED_AT));
			statement.setTimestamp(7, deletedAt == null ? null : Timestamp.valueOf(deletedAt));
			statement.executeUpdate();

			try (ResultSet keys = statement.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	private void assertRow(long id, String name, String searchName, String description, String imageUrl,
		boolean deleted) throws SQLException {
		try (Connection connection = openConnection();
			 PreparedStatement statement = connection.prepareStatement(
				 "SELECT name, search_name, description, image_url, deleted_at FROM tbl_product WHERE id = ?")) {
			statement.setLong(1, id);
			try (ResultSet row = statement.executeQuery()) {
				row.next();
				assertThat(row.getString("name")).isEqualTo(name);
				assertThat(row.getString("search_name")).isEqualTo(searchName);
				assertThat(row.getString("description")).isEqualTo(description);
				assertThat(row.getString("image_url")).isEqualTo(imageUrl);
				assertThat(row.getTimestamp("deleted_at") != null).isEqualTo(deleted);
			}
		}
	}

	private void assertHidden(long id, String name, int price) throws SQLException {
		assertThat(text("SELECT name FROM tbl_product WHERE id = " + id)).isEqualTo(name);
		assertThat(price(id)).isEqualTo(price);
		assertThat(deletedAt(id)).isNotNull();
		assertThat(timestamp("SELECT updated_at FROM tbl_product WHERE id = " + id)).isEqualTo(SEEDED_AT);
	}

	private int price(long id) throws SQLException {
		return Integer.parseInt(text("SELECT price FROM tbl_product WHERE id = " + id));
	}

	private LocalDateTime deletedAt(long id) throws SQLException {
		return timestamp("SELECT deleted_at FROM tbl_product WHERE id = " + id);
	}

	private LocalDateTime timestamp(String sql) throws SQLException {
		try (Connection connection = openConnection();
			 Statement statement = connection.createStatement();
			 ResultSet rows = statement.executeQuery(sql)) {
			rows.next();
			Timestamp value = rows.getTimestamp(1);
			return value == null ? null : value.toLocalDateTime();
		}
	}

	private String columnText(String attribute, String column) throws SQLException {
		return text("""
			SELECT %s FROM information_schema.columns
			WHERE table_schema = DATABASE() AND table_name = 'tbl_product' AND column_name = '%s'
			""".formatted(attribute, column));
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
			statement.execute(sql);
		}
	}

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
	}
}
