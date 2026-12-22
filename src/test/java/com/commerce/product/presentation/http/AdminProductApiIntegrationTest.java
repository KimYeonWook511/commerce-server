package com.commerce.product.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 운영자의 상품 등록·수정·삭제와 관리자 상세를 실제 애플리케이션과 DB 위에서 HTTP로 보낸다. 거부된 요청이 상품을
 * 만들거나 바꾸지 않는지와 등록·수정·삭제가 다음 조회에 보이는지는 커밋 경계를 지나야 드러나므로 대역으로 대신하지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class AdminProductApiIntegrationTest {

	private static final String ADMIN_TOKEN = "Bearer admin";
	private static final String VALID_BODY = """
		{"name": "product", "price": 10000, "status": "ON_SALE"}
		""";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private CreateOrderUseCase createOrderUseCase;

	@Autowired
	private OrderQueryService orderQueryService;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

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
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, orderPersistence, stockPersistence, productPersistence, memberPersistence
		);
	}

	// ── 등록 ─────────────────────────────────────────────

	@DisplayName("세 값만 넣은 등록은 201이고, 앞뒤 공백을 뗀 이름과 비어 있는 설명·대표 사진 주소가 응답과 관리자 상세에 온다")
	@Test
	void createProduct_whenRequiredValuesOnly_createsWithTrimmedName() throws Exception {
		JsonNode created = created("""
			{"name": "  basic tee  ", "price": 10000, "status": "ON_SALE"}
			""");

		assertThat(created.get("productId").asLong()).isPositive();
		assertThat(created.get("name").asText()).isEqualTo("basic tee");
		assertThat(created.get("price").asInt()).isEqualTo(10000);
		assertThat(created.get("status").asText()).isEqualTo("ON_SALE");
		assertThat(created.get("description").isNull()).isTrue();
		assertThat(created.get("imageUrl").isNull()).isTrue();
		assertThat(created.get("soldOut").asBoolean()).isTrue();
		assertThat(adminDetail(created.get("productId").asLong())).isEqualTo(created);
	}

	@DisplayName("다섯 값을 넣은 등록은 이름·대표 사진 주소만 다듬고 설명은 줄바꿈과 기호까지 그대로 담는다")
	@Test
	void createProduct_whenAllValues_keepsDescriptionAsWritten() throws Exception {
		JsonNode created = created("""
			{
			  "name": " oversized cotton shirt ",
			  "price": 25000,
			  "status": "SOLD_OUT",
			  "description": "  first line\\n<script>alert(1)</script>  ",
			  "imageUrl": "  https://example.com/shirt.png  "
			}
			""");

		JsonNode detail = adminDetail(created.get("productId").asLong());
		assertThat(detail.get("name").asText()).isEqualTo("oversized cotton shirt");
		assertThat(detail.get("description").asText()).isEqualTo("  first line\n<script>alert(1)</script>  ");
		assertThat(detail.get("imageUrl").asText()).isEqualTo("https://example.com/shirt.png");
		assertThat(detail.get("status").asText()).isEqualTo("SOLD_OUT");
		assertThat(detail.get("soldOut").asBoolean()).isTrue();
	}

	@DisplayName("판매 중으로 등록한 상품은 구매자에게 보이고 판매 중지로 등록한 상품은 보이지 않는다")
	@Test
	void createProduct_whenStoppedOrOnSale_visibleToBuyerOnlyWhenOnSale() throws Exception {
		long onSale = created(VALID_BODY).get("productId").asLong();
		long stopped = created("""
			{"name": "product", "price": 10000, "status": "STOPPED"}
			""").get("productId").asLong();

		assertThat(buyerProductIds()).contains(onSale).doesNotContain(stopped);
		perform(get("/products/" + onSale), 200);
		JsonNode notFound = perform(get("/products/" + stopped), 404);
		assertThat(notFound.get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
	}

	@DisplayName("같은 값으로 등록을 두 번 보내면 번호가 다른 상품 둘이 생기고 둘 다 관리자 상세로 보인다")
	@Test
	void createProduct_whenSameValuesTwice_createsTwoProducts() throws Exception {
		long first = created(VALID_BODY).get("productId").asLong();
		long second = created(VALID_BODY).get("productId").asLong();

		assertThat(first).isNotEqualTo(second);
		assertThat(adminDetail(first).get("name").asText()).isEqualTo("product");
		assertThat(adminDetail(second).get("name").asText()).isEqualTo("product");
		assertThat(productPersistence.count()).isEqualTo(2);
	}

	@DisplayName("입력 제약을 어긴 등록은 거부되고 상품이 생기지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"{\"name\": \" \", \"price\": 10000, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 3000000000, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 4294967297, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 9223372036854775808, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 1.5, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 1e3, \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": \"1000\", \"status\": \"ON_SALE\"}",
		"{\"name\": \"product\", \"price\": 10000, \"status\": \"on_sale\"}",
		"{\"name\": \"product\", \"price\": 10000, \"status\": 1}",
		"{\"name\": \"product\", \"price\": 10000, \"status\": \"ON_SALE\", \"imageUrl\": \"http://a\"}"
	})
	void createProduct_whenValueBreaksRule_createsNothing(String body) throws Exception {
		JsonNode response = perform(post("/admin/products").header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(body), 400);

		assertThat(response.get("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(response.get("data").size()).isEqualTo(1);
		assertThat(productPersistence.count()).isZero();
	}

	// ── 수정 ─────────────────────────────────────────────

	@DisplayName("입력 제약을 어긴 수정은 거부되고 상품의 값이 그대로다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"{\"name\": \"updated\", \"price\": 3000000000, \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": 4294967297, \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": 9223372036854775808, \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": 1.5, \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": 1e3, \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": \"1000\", \"status\": \"STOPPED\"}",
		"{\"name\": \"updated\", \"price\": 20000, \"status\": \"stopped\"}",
		"{\"name\": \"updated\", \"price\": 20000, \"status\": \"STOPPED\", \"description\": 1}"
	})
	void updateProduct_whenValueBreaksRule_leavesProductUnchanged(String body) throws Exception {
		JsonNode before = created("""
			{"name": "product", "price": 10000, "status": "ON_SALE", "description": "kept"}
			""");
		long productId = before.get("productId").asLong();

		JsonNode response = perform(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(body), 400);

		assertThat(response.get("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(adminDetail(productId)).isEqualTo(before);
	}

	@DisplayName("설명·대표 사진 주소를 빼거나 null·빈 문자열·공백뿐으로 보낸 수정 뒤 그 값이 null이고 다른 값은 보낸 대로다")
	@ParameterizedTest(name = "[{index}] 설명·대표 사진 주소: {0}")
	@ValueSource(strings = {"", ", \"description\": null, \"imageUrl\": null",
		", \"description\": \"\", \"imageUrl\": \"\"", ", \"description\": \"   \", \"imageUrl\": \"   \""})
	void updateProduct_whenOptionalValuesEmpty_clearsThem(String optionalFields) throws Exception {
		long productId = created("""
			{
			  "name": "product",
			  "price": 10000,
			  "status": "ON_SALE",
			  "description": "description",
			  "imageUrl": "https://example.com/a.png"
			}
			""").get("productId").asLong();

		JsonNode updated = perform(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \" updated \", \"price\": 20000, \"status\": \"STOPPED\"" + optionalFields + "}"),
			200).get("data");

		JsonNode detail = adminDetail(productId);
		assertThat(detail).isEqualTo(updated);
		assertThat(detail.get("description").isNull()).isTrue();
		assertThat(detail.get("imageUrl").isNull()).isTrue();
		assertThat(detail.get("name").asText()).isEqualTo("updated");
		assertThat(detail.get("price").asInt()).isEqualTo(20000);
		assertThat(detail.get("status").asText()).isEqualTo("STOPPED");
	}

	@DisplayName("주문을 만든 뒤 그 상품의 가격을 바꿔도 그 주문의 단가와 주문 금액은 그대로다")
	@Test
	void updateProduct_whenPriceChangedAfterOrder_keepsOrderUnitPriceAndAmount() throws Exception {
		Long memberId = saveMember();
		long productId = created(VALID_BODY).get("productId").asLong();
		Long orderId = createOrderWithPayment(memberId, productId);

		perform(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"product\", \"price\": 30000, \"status\": \"ON_SALE\"}"), 200);

		OrderHistoryDetailResult order = orderQueryService.getMyOrder(memberId, orderId);
		assertThat(order.totalPrice()).isEqualTo(20_000);
		assertThat(order.items()).singleElement()
			.satisfies(item -> assertThat(item.unitPrice()).isEqualTo(10_000));
		assertThat(productPersistence.findById(productId).map(Product::getPrice)).contains(30_000);
	}

	// ── 관리자 상세 ─────────────────────────────────────────────

	@DisplayName("판매 중지 상품의 관리자 상세에 일곱 값이 오고, 삭제한 상품은 PRODUCT_NOT_FOUND다")
	@Test
	void getAdminProduct_whenStoppedOrDeleted_returnsDetailOrNotFound() throws Exception {
		long stopped = created("""
			{"name": "stopped", "price": 10000, "status": "STOPPED"}
			""").get("productId").asLong();
		long deleted = created(VALID_BODY).get("productId").asLong();
		perform(delete("/admin/products/" + deleted)
			.header("Authorization", ADMIN_TOKEN), 200);

		JsonNode detail = adminDetail(stopped);
		assertThat(detail.size()).isEqualTo(7);
		assertThat(detail.get("productId").asLong()).isEqualTo(stopped);
		assertThat(detail.get("status").asText()).isEqualTo("STOPPED");
		assertThat(detail.get("soldOut").asBoolean()).isTrue();

		JsonNode notFound = perform(get("/admin/products/" + deleted).header("Authorization", ADMIN_TOKEN), 404);
		assertThat(notFound.get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
	}

	@DisplayName("관리자 상세의 품절로 보이는지는 재고 수량을 따른다")
	@Test
	void getAdminProduct_whenStockExists_returnsNotSoldOut() throws Exception {
		long productId = created(VALID_BODY).get("productId").asLong();
		stockPersistence.save(Stock.create(productId, 1));

		assertThat(adminDetail(productId).get("soldOut").asBoolean()).isFalse();
	}

	// ── 삭제 ─────────────────────────────────────────────

	@DisplayName("삭제는 data가 null인 200이고, 그 뒤 관리자 상세와 구매자 목록·상세에 보이지 않으며 다시 수정·삭제하면 PRODUCT_NOT_FOUND다")
	@Test
	void deleteProduct_whenDeleted_hiddenEverywhereAndNotFoundAgain() throws Exception {
		long productId = created(VALID_BODY).get("productId").asLong();
		stockPersistence.save(Stock.create(productId, 10));

		JsonNode deleted = perform(delete("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN), 200);

		assertThat(deleted.get("code").asText()).isEqualTo("SUCCESS");
		assertThat(deleted.get("data").isNull()).isTrue();
		assertThat(buyerProductIds()).doesNotContain(productId);
		assertNotFound(get("/products/" + productId));
		assertNotFound(get("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN));
		assertNotFound(put("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(VALID_BODY));
		assertNotFound(delete("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN));
		assertThat(productPersistence.findById(productId).map(Product::getDeletedAt)).isPresent();
	}

	@DisplayName("삭제한 상품이 든 주문의 주문 상세에는 그 상품의 이름이 그대로 온다")
	@Test
	void deleteProduct_whenOrderedBeforeDeletion_orderDetailKeepsProductName() throws Exception {
		Long memberId = saveMember();
		long productId = created(VALID_BODY).get("productId").asLong();
		Long orderId = createOrderWithPayment(memberId, productId);

		perform(delete("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN), 200);

		OrderHistoryDetailResult order = orderQueryService.getMyOrder(memberId, orderId);
		assertThat(order.productName()).isEqualTo("product");
		assertThat(order.items()).singleElement()
			.satisfies(item -> assertThat(item.productName()).isEqualTo("product"));
	}

	private void assertNotFound(MockHttpServletRequestBuilder request) throws Exception {
		assertThat(perform(request, 404).get("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
	}

	private Long saveMember() {
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("product-order@example.com"), "password123", MemberUsername.from("prodorder"))).getId();
	}

	/** 가격 10,000원인 상품 두 개의 주문을 만든다. 주문 상세는 결제 시도가 있는 주문만 보여 주므로 확인 중인 결제를 둔다 */
	private Long createOrderWithPayment(Long memberId, long productId) {
		stockPersistence.save(Stock.create(productId, 10));
		Long orderId = createOrderUseCase.createOrder(OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey("product-order")
			.items(List.of(OrderCreateItem.builder().productId(productId).quantity(2).build()))
			.expectedAmount(20_000)
			.orderSource(OrderSource.DIRECT)
			.build()).getOrderId();
		Payment payment = Payment.start(orderId, memberId, PaymentPg.TOSSPAYMENTS, "PRODUCTORDER1", "product-order", 20_000);
		payment.markInProgress("pg-key", LocalDateTime.now());
		paymentPersistence.save(payment);
		return orderId;
	}

	private JsonNode created(String body) throws Exception {
		return perform(post("/admin/products").header("Authorization", ADMIN_TOKEN)
			.contentType(MediaType.APPLICATION_JSON).content(body), 201).get("data");
	}

	private JsonNode adminDetail(long productId) throws Exception {
		return perform(get("/admin/products/" + productId).header("Authorization", ADMIN_TOKEN), 200).get("data");
	}

	private List<Long> buyerProductIds() throws Exception {
		JsonNode products = perform(get("/products"), 200).get("data").get("products");
		return StreamSupport.stream(products.spliterator(), false)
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
