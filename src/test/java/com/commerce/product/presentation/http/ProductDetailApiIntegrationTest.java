package com.commerce.product.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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
 * 구매자 상품 상세를 실제 애플리케이션과 MySQL 위에서 HTTP로 부른다. 등록·수정·재고 변경이 다음 상세·목록 조회에
 * 보이는지는 커밋 경계를 지나야 드러나므로 대역으로 대신하지 않는다.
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
class ProductDetailApiIntegrationTest {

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

	// ── 값 ─────────────────────────────────────────────

	@DisplayName("로그인 없이 구매자에게 보이는 상품의 상세를 조회하면 일곱 값을 받는다")
	@Test
	void detail_whenAnonymous_returnsSevenValues() throws Exception {
		Long productId = productPersistence.save(Product.create(
			"cotton tee", 15000, "soft cotton", "https://example.com/tee.png", ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, 3));

		JsonNode detail = detail(productId);

		assertThat(detail.size()).isEqualTo(7);
		assertThat(detail.get("productId").asLong()).isEqualTo(productId);
		assertThat(detail.get("name").asText()).isEqualTo("cotton tee");
		assertThat(detail.get("price").asInt()).isEqualTo(15000);
		assertThat(detail.get("description").asText()).isEqualTo("soft cotton");
		assertThat(detail.get("imageUrl").asText()).isEqualTo("https://example.com/tee.png");
		assertThat(detail.get("soldOut").asBoolean()).isFalse();
		assertThat(detail.get("stockQuantity").asInt()).isEqualTo(3);
	}

	@DisplayName("줄바꿈과 <script>가 든 설명은 바꾸지 않고 등록한 그대로 돌려준다")
	@Test
	void detail_whenDescriptionHasNewlinesAndMarkup_returnsItUnchanged() throws Exception {
		String description = "첫 줄\n<script>alert('x')</script>\r\n  &amp; 끝  ";
		long productId = createViaApi(Map.of("name", "product", "price", 10000, "status", "ON_SALE",
			"description", description));

		assertThat(detail(productId).get("description").asText()).isEqualTo(description);
	}

	// ── 찾을 수 없음 ─────────────────────────────────────────────

	@DisplayName("판매 중지·삭제·없는 상품과 양의 정수가 아니거나 64비트를 넘는 상품 번호는 모두 같은 PRODUCT_NOT_FOUND 응답을 받는다")
	@Test
	void detail_whenHiddenMissingOrInvalidId_returnsIdenticalProductNotFound() throws Exception {
		Long stopped = productPersistence.save(Product.create("stopped", 1000, null, null, ProductStatus.STOPPED))
			.getId();
		Product deletedProduct = Product.create("deleted", 1000, null, null, ProductStatus.ON_SALE);
		deletedProduct.softDelete();
		Long deleted = productPersistence.save(deletedProduct).getId();
		stockPersistence.save(Stock.create(stopped, 5));
		stockPersistence.save(Stock.create(deleted, 5));

		JsonNode expected = perform(get("/products/" + (deleted + 1000)), 404);
		assertThat(expected.get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
		assertThat(expected.get("data").isNull()).isTrue();

		for (String productId : List.of(String.valueOf(stopped), String.valueOf(deleted),
			"0", "-1", "abc", "9223372036854775808", "99999999999999999999999999")) {
			assertThat(perform(get("/products/" + productId), 404)).as(productId).isEqualTo(expected);
		}
	}

	// ── 품절로 보이는지 ─────────────────────────────────────────────

	@DisplayName("판매 상태가 품절이거나 재고가 0이거나 재고 정보가 없으면 상세에 품절로 보이고, 판매 중이고 재고가 1 이상이면 아니다")
	@Test
	void detail_whenStatusAndStockVary_showsSoldOutByStatusOrStock() throws Exception {
		Long soldOutWithStock = save("sold out with stock", ProductStatus.SOLD_OUT);
		stockPersistence.save(Stock.create(soldOutWithStock, 5));
		Long onSaleZeroStock = save("on sale zero stock", ProductStatus.ON_SALE);
		stockPersistence.save(Stock.create(onSaleZeroStock, 0));
		Long onSaleNoStock = save("on sale no stock", ProductStatus.ON_SALE);
		Long onSaleWithStock = save("on sale with stock", ProductStatus.ON_SALE);
		stockPersistence.save(Stock.create(onSaleWithStock, 1));

		assertSoldOut(soldOutWithStock, true, 5);
		assertSoldOut(onSaleZeroStock, true, 0);
		assertSoldOut(onSaleNoStock, true, 0);
		assertSoldOut(onSaleWithStock, false, 1);
	}

	@DisplayName("등록만 하고 재고를 만들지 않은 상품은 상세에 품절로 보인다")
	@Test
	void detail_whenProductOnlyRegistered_showsSoldOut() throws Exception {
		long productId = createViaApi(Map.of("name", "new", "price", 10000, "status", "ON_SALE"));

		assertSoldOut(productId, true, 0);
	}

	@DisplayName("판매 중인 상품의 재고를 0으로 줄이면 품절로 보이지만 관리자 상세의 판매 상태는 ON_SALE이고, 다시 늘리면 품절로 보이지 않는다")
	@Test
	void detail_whenStockDropsToZeroAndRecovers_togglesSoldOutKeepingOnSale() throws Exception {
		long productId = createViaApi(Map.of("name", "product", "price", 10000, "status", "ON_SALE"));
		stockPersistence.save(Stock.create(productId, 2));
		assertSoldOut(productId, false, 2);

		changeStock(productId, -2);

		assertSoldOut(productId, true, 0);
		assertThat(buyerListValue(productId, "soldOut")).isEqualTo("true");
		JsonNode adminDetail = perform(get("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN), 200)
			.get("data");
		assertThat(adminDetail.get("status").asText()).isEqualTo("ON_SALE");
		assertThat(adminDetail.get("soldOut").asBoolean()).isTrue();

		changeStock(productId, 3);

		assertSoldOut(productId, false, 3);
		assertThat(buyerListValue(productId, "soldOut")).isEqualTo("false");
	}

	// ── 수정과 판매 상태 바꾸기 ─────────────────────────────────────────────

	@DisplayName("수정이 성공한 뒤 보낸 목록·상세 조회에 바뀐 이름·가격·대표 사진 주소가 온다")
	@Test
	void listAndDetail_whenUpdated_returnChangedValues() throws Exception {
		long productId = createViaApi(Map.of("name", "before", "price", 10000, "status", "ON_SALE",
			"imageUrl", "https://example.com/before.png"));

		updateViaApi(productId, Map.of("name", "after", "price", 25000, "status", "ON_SALE",
			"imageUrl", "https://example.com/after.png"));

		JsonNode detail = detail(productId);
		assertThat(detail.get("name").asText()).isEqualTo("after");
		assertThat(detail.get("price").asInt()).isEqualTo(25000);
		assertThat(detail.get("imageUrl").asText()).isEqualTo("https://example.com/after.png");
		assertThat(buyerListValue(productId, "name")).isEqualTo("after");
		assertThat(buyerListValue(productId, "price")).isEqualTo("25000");
		assertThat(buyerListValue(productId, "imageUrl")).isEqualTo("https://example.com/after.png");
	}

	@DisplayName("판매 중지로 바꾸면 구매자 상세가 PRODUCT_NOT_FOUND이고, 판매 중으로 되돌리면 다시 보인다")
	@Test
	void detail_whenStatusChangedToStoppedAndBack_hidesAndShowsProduct() throws Exception {
		Map<String, Object> onSale = Map.of("name", "product", "price", 10000, "status", "ON_SALE");
		long productId = createViaApi(onSale);

		updateViaApi(productId, Map.of("name", "product", "price", 10000, "status", "STOPPED"));
		assertThat(perform(get("/products/" + productId), 404).get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
		assertThat(buyerProductIds()).doesNotContain(productId);

		updateViaApi(productId, onSale);
		assertThat(detail(productId).get("productId").asLong()).isEqualTo(productId);
		assertThat(buyerProductIds()).containsExactly(productId);
	}

	@DisplayName("삭제한 뒤에는 구매자 상세가 PRODUCT_NOT_FOUND이고 구매자·관리자 목록에도 없다")
	@Test
	void detailAndLists_whenDeleted_doNotShowProduct() throws Exception {
		long productId = createViaApi(Map.of("name", "product", "price", 10000, "status", "ON_SALE"));
		stockPersistence.save(Stock.create(productId, 10));

		perform(delete("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN), 200);

		assertThat(perform(get("/products/" + productId), 404).get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
		assertThat(buyerProductIds()).doesNotContain(productId);
		assertThat(productIds(perform(get("/admin/products").header("Authorization", ADMIN_TOKEN), 200)))
			.doesNotContain(productId);
	}

	private Long save(String name, ProductStatus status) {
		return productPersistence.save(Product.create(name, 1000, null, null, status)).getId();
	}

	/** 재고 행을 읽어 도메인 메서드로 늘리거나 줄인 뒤 커밋한다 */
	private void changeStock(long productId, int delta) {
		Stock stock = stockPersistence.findByProductId(productId).orElseThrow();
		if (delta < 0) {
			stock.decrease(-delta);
		} else {
			stock.increase(delta);
		}
		stockPersistence.save(stock);
	}

	private void assertSoldOut(long productId, boolean soldOut, int stockQuantity) throws Exception {
		JsonNode detail = detail(productId);
		assertThat(detail.get("soldOut").asBoolean()).as("soldOut of %d", productId).isEqualTo(soldOut);
		assertThat(detail.get("stockQuantity").asInt()).as("stockQuantity of %d", productId).isEqualTo(stockQuantity);
	}

	private long createViaApi(Map<String, Object> body) throws Exception {
		return perform(post("/admin/products").header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)), 201)
			.get("data").get("productId").asLong();
	}

	private void updateViaApi(long productId, Map<String, Object> body) throws Exception {
		perform(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)), 200);
	}

	private JsonNode detail(long productId) throws Exception {
		return perform(get("/products/" + productId), 200).get("data");
	}

	private List<Long> buyerProductIds() throws Exception {
		return productIds(perform(get("/products"), 200));
	}

	private String buyerListValue(long productId, String field) throws Exception {
		JsonNode products = perform(get("/products"), 200).get("data").get("products");
		return StreamSupport.stream(products.spliterator(), false)
			.filter(product -> product.get("productId").asLong() == productId)
			.findFirst()
			.orElseThrow()
			.get(field)
			.asText();
	}

	private static List<Long> productIds(JsonNode response) {
		return StreamSupport.stream(response.get("data").get("products").spliterator(), false)
			.map(product -> product.get("productId").asLong())
			.toList();
	}

	private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		var response = mockMvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}
}
