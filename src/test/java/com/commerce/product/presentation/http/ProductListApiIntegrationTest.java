package com.commerce.product.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 구매자 목록과 관리자 목록을 실제 애플리케이션과 MySQL 위에서 HTTP로 부른다. 검색은 MySQL의 문자 비교와 LIKE
 * 이스케이프에, 정렬과 나눠 보기는 MySQL의 정렬과 건너뛰기에 기대므로 대역으로 대신하지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class ProductListApiIntegrationTest {

	private static final String ADMIN_TOKEN = "Bearer admin";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		willReturn(new AuthenticationContext(1L, Role.ROLE_ADMIN)).given(tokenValidator).validate("admin");
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(stockPersistence, productPersistence);
	}

	/** 같은 검색·정렬·나눠 보기를 두 목록에 똑같이 돌린다 */
	enum ListApi {
		BUYER("/products", false),
		ADMIN("/admin/products", true);

		private final String path;
		private final boolean admin;

		ListApi(String path, boolean admin) {
			this.path = path;
			this.admin = admin;
		}
	}

	// ── 보이는 상품과 값 ─────────────────────────────────────────────

	@DisplayName("구매자 목록은 로그인 없이 판매 중·품절 상품만 주고, 상품마다 다섯 값을 준다")
	@Test
	void buyerList_whenStatusesMixed_returnsOnlyOnSaleAndSoldOutWithFiveValues() throws Exception {
		Long onSale = save("on sale", 1000, ProductStatus.ON_SALE, "https://example.com/a.png");
		Long soldOut = save("sold out", 1000, ProductStatus.SOLD_OUT, null);
		save("stopped", 1000, ProductStatus.STOPPED, null);
		saveDeleted("deleted", ProductStatus.ON_SALE);

		JsonNode page = list(ListApi.BUYER, null, null, null);

		assertThat(page.get("totalCount").asLong()).isEqualTo(2);
		assertThat(page.get("totalPages").asLong()).isEqualTo(1);
		assertThat(ids(page)).containsExactly(soldOut, onSale);
		JsonNode first = page.get("products").get(0);
		assertThat(first.size()).isEqualTo(5);
		assertThat(first.get("name").asText()).isEqualTo("sold out");
		assertThat(first.get("price").asInt()).isEqualTo(1000);
		assertThat(first.get("imageUrl").isNull()).isTrue();
		assertThat(first.get("soldOut").asBoolean()).isTrue();
		assertThat(page.get("products").get(1).get("imageUrl").asText()).isEqualTo("https://example.com/a.png");
	}

	@DisplayName("관리자 목록은 세 판매 상태를 모두 주고 삭제한 상품은 빼며, 상품마다 일곱 값을 준다")
	@Test
	void adminList_whenStatusesMixed_returnsAllButDeletedWithSevenValues() throws Exception {
		Long onSale = save("on sale", 1000, ProductStatus.ON_SALE, null);
		Long soldOut = save("sold out", 1000, ProductStatus.SOLD_OUT, null);
		Long stopped = save("stopped", 1000, ProductStatus.STOPPED, null);
		saveDeleted("deleted", ProductStatus.STOPPED);

		JsonNode page = list(ListApi.ADMIN, null, null, null);

		assertThat(page.get("totalCount").asLong()).isEqualTo(3);
		assertThat(ids(page)).containsExactly(stopped, soldOut, onSale);
		assertThat(values(page, "status")).containsExactly("STOPPED", "SOLD_OUT", "ON_SALE");
		assertThat(page.get("products")).allSatisfy(product -> assertThat(product.size()).isEqualTo(7));
	}

	// ── 품절로 보이는지 ─────────────────────────────────────────────

	@DisplayName("판매 상태가 품절이거나 재고가 0이거나 재고 정보가 없으면 품절로 보이고, 판매 중이고 재고가 1 이상이면 아니다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenStatusAndStockVary_showsSoldOutByStatusOrStock(ListApi api) throws Exception {
		Long soldOutWithStock = save("sold out with stock", 1000, ProductStatus.SOLD_OUT, null);
		stockPersistence.save(Stock.create(soldOutWithStock, 5));
		Long onSaleZeroStock = save("on sale zero stock", 1000, ProductStatus.ON_SALE, null);
		stockPersistence.save(Stock.create(onSaleZeroStock, 0));
		Long onSaleNoStock = save("on sale no stock", 1000, ProductStatus.ON_SALE, null);
		Long onSaleWithStock = save("on sale with stock", 1000, ProductStatus.ON_SALE, null);
		stockPersistence.save(Stock.create(onSaleWithStock, 1));

		JsonNode page = list(api, null, null, null);

		assertThat(ids(page)).containsExactly(onSaleWithStock, onSaleNoStock, onSaleZeroStock, soldOutWithStock);
		assertThat(values(page, "soldOut")).containsExactly("false", "true", "true", "true");
	}

	@DisplayName("등록만 하고 재고를 만들지 않은 상품은 구매자 목록에 품절로 보인다")
	@Test
	void buyerList_whenProductOnlyRegistered_showsSoldOut() throws Exception {
		long productId = createViaApi("{\"name\": \"new\", \"price\": 10000, \"status\": \"ON_SALE\"}");

		JsonNode page = list(ListApi.BUYER, null, null, null);

		assertThat(ids(page)).containsExactly(productId);
		assertThat(page.get("products").get(0).get("soldOut").asBoolean()).isTrue();
	}

	// ── 판매 상태 바꾸기와 등록 ─────────────────────────────────────────────

	@DisplayName("판매 중지로 바꾸면 구매자 목록에서 빠지고 관리자 목록에 STOPPED로 남으며, 판매 중으로 되돌리면 구매자 목록에 다시 보인다")
	@Test
	void lists_whenStatusChangedToStoppedAndBack_hideAndShowInBuyerList() throws Exception {
		long productId = createViaApi("{\"name\": \"product\", \"price\": 10000, \"status\": \"ON_SALE\"}");

		updateViaApi(productId, "{\"name\": \"product\", \"price\": 10000, \"status\": \"STOPPED\"}");
		assertThat(ids(list(ListApi.BUYER, null, null, null))).doesNotContain(productId);
		JsonNode adminPage = list(ListApi.ADMIN, null, null, null);
		assertThat(ids(adminPage)).containsExactly(productId);
		assertThat(values(adminPage, "status")).containsExactly("STOPPED");

		updateViaApi(productId, "{\"name\": \"product\", \"price\": 10000, \"status\": \"ON_SALE\"}");
		assertThat(ids(list(ListApi.BUYER, null, null, null))).containsExactly(productId);
	}

	@DisplayName("같은 값으로 두 번 등록하면 번호가 다른 상품 둘이 관리자 목록에 보인다")
	@Test
	void adminList_whenSameValuesRegisteredTwice_showsBoth() throws Exception {
		String body = "{\"name\": \"same\", \"price\": 10000, \"status\": \"ON_SALE\"}";
		long first = createViaApi(body);
		long second = createViaApi(body);

		JsonNode page = list(ListApi.ADMIN, null, null, null);

		assertThat(first).isNotEqualTo(second);
		assertThat(ids(page)).containsExactly(second, first);
		assertThat(values(page, "name")).containsExactly("same", "same");
	}

	// ── 검색 ─────────────────────────────────────────────

	@DisplayName("상품 이름의 어디에든 검색어가 든 상품만 찾고, 영문 대소문자와 검색어의 앞뒤 공백은 따지지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenKeywordGiven_findsContainingNamesIgnoringCaseAndSpaces(ListApi api) throws Exception {
		Long overfit = save("오버핏 코튼 티셔츠", 1000, ProductStatus.ON_SALE, null);
		Long shirtFirst = save("셔츠 원피스", 1000, ProductStatus.ON_SALE, null);
		save("코튼 바지", 1000, ProductStatus.ON_SALE, null);
		Long upper = save("Basic SHIRT", 1000, ProductStatus.ON_SALE, null);
		Long mixed = save("Oxford Shirt Blue", 1000, ProductStatus.ON_SALE, null);
		save("shorts", 1000, ProductStatus.ON_SALE, null);

		assertThat(ids(list(api, "셔츠", null, null))).containsExactly(shirtFirst, overfit);
		assertThat(ids(list(api, " 셔츠 ", null, null))).containsExactly(shirtFirst, overfit);
		assertThat(ids(list(api, "SHIRT", null, null))).containsExactly(mixed, upper);
		assertThat(ids(list(api, "shirt", null, null))).containsExactly(mixed, upper);
		assertThat(ids(list(api, "sHiRt", null, null))).containsExactly(mixed, upper);
	}

	@DisplayName("%·_·역슬래시로 찾으면 이름에 그 글자가 든 상품만 온다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenKeywordIsLikeSymbol_findsOnlyThatCharacter(ListApi api) throws Exception {
		Long percent = save("100% cotton", 1000, ProductStatus.ON_SALE, null);
		Long underscore = save("snake_case tee", 1000, ProductStatus.ON_SALE, null);
		Long backslash = save("back\\slash", 1000, ProductStatus.ON_SALE, null);
		save("plain tee", 1000, ProductStatus.ON_SALE, null);

		assertThat(ids(list(api, "%", null, null))).containsExactly(percent);
		assertThat(ids(list(api, "_", null, null))).containsExactly(underscore);
		assertThat(ids(list(api, "\\", null, null))).containsExactly(backslash);
		assertThat(ids(list(api, "0% c", null, null))).containsExactly(percent);
	}

	@DisplayName("검색은 영문 대소문자만 무시하고 악센트·전각이 다른 글자는 같게 보지 않으며, 영문 밖의 대문자는 그 글자 그대로 찾힌다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenKeywordDiffersOnlyByAccentWidthOrNonLatinCase_doesNotMatch(ListApi api) throws Exception {
		Long accented = save("café latte", 1000, ProductStatus.ON_SALE, null);
		Long plain = save("cafe mocha", 1000, ProductStatus.ON_SALE, null);
		Long fullWidth = save("ＡＢＣ mug", 1000, ProductStatus.ON_SALE, null);
		Long halfWidth = save("ABC cup", 1000, ProductStatus.ON_SALE, null);
		Long upperOmega = save("ΩMEGA watch", 1000, ProductStatus.ON_SALE, null);
		Long lowerOmega = save("ωmega band", 1000, ProductStatus.ON_SALE, null);

		assertThat(ids(list(api, "café", null, null))).containsExactly(accented);
		assertThat(ids(list(api, "cafe", null, null))).containsExactly(plain);
		assertThat(ids(list(api, "abc", null, null))).containsExactly(halfWidth);
		assertThat(ids(list(api, "ＡＢＣ", null, null))).containsExactly(fullWidth);
		assertThat(ids(list(api, "Ω", null, null))).containsExactly(upperOmega);
		assertThat(ids(list(api, "ω", null, null))).containsExactly(lowerOmega);
		assertThat(ids(list(api, "ΩMEGA", null, null))).containsExactly(upperOmega);
	}

	@DisplayName("빈 검색어와 공백뿐인 검색어는 검색하지 않은 것과 같은 목록을 준다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenKeywordBlank_returnsSameAsNoKeyword(ListApi api) throws Exception {
		save("first", 1000, ProductStatus.ON_SALE, null);
		save("second", 2000, ProductStatus.ON_SALE, null);

		JsonNode withoutKeyword = list(api, null, null, null);

		assertThat(list(api, "", null, null)).isEqualTo(withoutKeyword);
		assertThat(list(api, "   ", null, null)).isEqualTo(withoutKeyword);
		assertThat(withoutKeyword.get("totalCount").asLong()).isEqualTo(2);
	}

	// ── 정렬 ─────────────────────────────────────────────

	@DisplayName("최신 등록순·가격 낮은 순·가격 높은 순으로 정렬하고, 가격이 같으면 나중 등록이 먼저, 같은 때 등록한 상품은 몇 번을 조회해도 같은 순서다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenSorted_ordersByPriceThenLatestWithStableTies(ListApi api) throws Exception {
		LocalDateTime base = LocalDateTime.of(2026, 1, 1, 0, 0);
		Long oldExpensive = saveAt("old expensive", 3000, base);
		Long cheap = saveAt("cheap", 1000, base.plusHours(1));
		Long newExpensive = saveAt("new expensive", 3000, base.plusHours(2));
		Long sameTimeA = saveAt("same time a", 2000, base.plusHours(2));
		Long sameTimeB = saveAt("same time b", 2000, base.plusHours(2));

		List<Long> latest = List.of(sameTimeB, sameTimeA, newExpensive, cheap, oldExpensive);
		List<Long> priceAsc = List.of(cheap, sameTimeB, sameTimeA, newExpensive, oldExpensive);
		List<Long> priceDesc = List.of(newExpensive, oldExpensive, sameTimeB, sameTimeA, cheap);
		for (int i = 0; i < 3; i++) {
			assertThat(ids(list(api, null, null, null))).containsExactlyElementsOf(latest);
			assertThat(ids(list(api, null, "LATEST", null))).containsExactlyElementsOf(latest);
			assertThat(ids(list(api, null, "PRICE_ASC", null))).containsExactlyElementsOf(priceAsc);
			assertThat(ids(list(api, null, "PRICE_DESC", null))).containsExactlyElementsOf(priceDesc);
		}
	}

	// ── 나눠 보기 ─────────────────────────────────────────────

	@DisplayName("상품이 45개면 20·20·5·빈 목록이고 어느 페이지나 전체 45·페이지 3이며, 64비트를 넘는 페이지 번호도 빈 목록이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenFortyFiveProducts_splitsIntoPagesOfTwenty(ListApi api) throws Exception {
		List<Long> saved = new ArrayList<>();
		IntStream.rangeClosed(1, 45)
			.forEach(i -> saved.add(save("product " + i, 1000 * i, ProductStatus.ON_SALE, null)));
		List<Long> expected = saved.stream().sorted(Comparator.reverseOrder()).toList();

		List<Long> collected = new ArrayList<>();
		int[] sizes = {20, 20, 5, 0};
		for (int page = 1; page <= 4; page++) {
			JsonNode result = list(api, null, null, String.valueOf(page));
			assertThat(result.get("products").size()).isEqualTo(sizes[page - 1]);
			assertThat(result.get("totalCount").asLong()).isEqualTo(45);
			assertThat(result.get("totalPages").asLong()).isEqualTo(3);
			collected.addAll(ids(result));
		}
		assertThat(collected).containsExactlyElementsOf(expected);

		JsonNode huge = list(api, null, null, "99999999999999999999999999");
		assertThat(huge.get("products").size()).isZero();
		assertThat(huge.get("totalCount").asLong()).isEqualTo(45);
		assertThat(huge.get("totalPages").asLong()).isEqualTo(3);
	}

	@DisplayName("검색에 걸린 상품이 없으면 1페이지는 빈 목록이고 전체 상품 수와 페이지 수는 0이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(ListApi.class)
	void list_whenNothingMatches_returnsEmptyWithZeroCounts(ListApi api) throws Exception {
		save("product", 1000, ProductStatus.ON_SALE, null);

		JsonNode result = list(api, "nothing", null, null);

		assertThat(result.get("products").size()).isZero();
		assertThat(result.get("totalCount").asLong()).isZero();
		assertThat(result.get("totalPages").asLong()).isZero();
	}

	@DisplayName("검색과 가격 낮은 순을 함께 걸어 넘긴 페이지는 걸린 상품 전체를 늘어놓아 20개씩 자른 것과 같고, 숨긴 상품은 오지도 세지도 않는다")
	@Test
	void lists_whenKeywordSortAndPageCombined_matchSlicesOfWholeSortedResult() throws Exception {
		List<Long> onSaleMatches = new ArrayList<>();
		List<Long> stoppedMatches = new ArrayList<>();
		for (int i = 0; i < 25; i++) {
			onSaleMatches.add(save("Basic Tee " + i, 1000 * (i % 7 + 1), ProductStatus.ON_SALE, null));
		}
		for (int i = 0; i < 3; i++) {
			stoppedMatches.add(save("Stopped Tee " + i, 1000 * (i + 1), ProductStatus.STOPPED, null));
		}
		saveDeleted("Deleted Tee", ProductStatus.ON_SALE);
		saveDeleted("Deleted Stopped Tee", ProductStatus.STOPPED);
		for (int i = 0; i < 5; i++) {
			save("pants " + i, 500, ProductStatus.ON_SALE, null);
		}

		assertPagedLikeWhole(ListApi.BUYER, onSaleMatches);
		List<Long> adminMatches = new ArrayList<>(onSaleMatches);
		adminMatches.addAll(stoppedMatches);
		assertPagedLikeWhole(ListApi.ADMIN, adminMatches);
	}

	/** 등록 순서대로 저장해 등록한 때와 상품 번호가 같은 방향이므로, 가격 오름차순 뒤 상품 번호 내림차순이 기대 순서다 */
	private void assertPagedLikeWhole(ListApi api, List<Long> matches) throws Exception {
		List<Long> expected = matches.stream()
			.sorted(Comparator.comparing((Long id) -> productPersistence.findById(id).orElseThrow().getPrice())
				.thenComparing(Comparator.reverseOrder()))
			.toList();
		long expectedPages = (expected.size() + 19) / 20;

		List<Long> collected = new ArrayList<>();
		for (int page = 1; page <= expectedPages + 1; page++) {
			JsonNode result = list(api, "TEE", "PRICE_ASC", String.valueOf(page));
			assertThat(result.get("totalCount").asLong()).isEqualTo(expected.size());
			assertThat(result.get("totalPages").asLong()).isEqualTo(expectedPages);
			collected.addAll(ids(result));
		}
		assertThat(collected).containsExactlyElementsOf(expected);
	}

	private Long save(String name, int price, ProductStatus status, String imageUrl) {
		return productPersistence.save(Product.create(name, price, null, imageUrl, status)).getId();
	}

	private Long saveAt(String name, int price, LocalDateTime createdAt) {
		Long productId = save(name, price, ProductStatus.ON_SALE, null);
		productPersistence.moveCreatedAt(productId, createdAt);
		return productId;
	}

	private void saveDeleted(String name, ProductStatus status) {
		Product product = Product.create(name, 1000, null, null, status);
		product.softDelete();
		productPersistence.save(product);
	}

	private long createViaApi(String body) throws Exception {
		return perform(post("/admin/products").header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(body), 201).get("data").get("productId").asLong();
	}

	private void updateViaApi(long productId, String body) throws Exception {
		perform(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(body), 200);
	}

	private JsonNode list(ListApi api, String keyword, String sort, String page) throws Exception {
		MockHttpServletRequestBuilder request = get(api.path);
		if (api.admin) {
			request.header("Authorization", ADMIN_TOKEN);
		}
		if (keyword != null) {
			request.param("keyword", keyword);
		}
		if (sort != null) {
			request.param("sort", sort);
		}
		if (page != null) {
			request.param("page", page);
		}
		return perform(request, 200).get("data");
	}

	private static List<Long> ids(JsonNode page) {
		return StreamSupport.stream(page.get("products").spliterator(), false)
			.map(product -> product.get("productId").asLong())
			.toList();
	}

	private static List<String> values(JsonNode page, String field) {
		return StreamSupport.stream(page.get("products").spliterator(), false)
			.map(product -> product.get(field).asText())
			.toList();
	}

	private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		var response = mockMvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}
}
