package com.commerce.order.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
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
 * 진행 중인 주문 조회를 실제 DB 위에서 HTTP로 보내, 주문 생성·결제·취소·주문 만료를 거친 주문이 진행 중인 주문으로
 * 보이는지와 응답 값을 본다. 재고는 상품 조회로 보고, 결제사는 테스트용 결제사가 맡는다.
 *
 * <p>시계는 실제 시각에 테스트가 옮긴 만큼을 더한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class
})
class OrderInProgressApiIntegrationTest {

	private static final String TOKEN_PREFIX = "member-";
	private static final int APPLE_PRICE = 10_000;
	private static final int PEAR_PRICE = 3_000;
	private static final int STOCK = 100;
	private static final Duration PAST_DEADLINE = Duration.ofMinutes(61);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	private final AtomicReference<Duration> clockOffset = new AtomicReference<>(Duration.ZERO);

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
		clockOffset.set(Duration.ZERO);
		willAnswer(invocation -> Instant.now().plus(clockOffset.get())).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
		pgAuthFailureAlert.onAuthPassed();
		// 토큰 "member-<회원 번호>"를 그 회원의 로그인으로 받는다.
		willAnswer(invocation -> new AuthenticationContext(
			Long.parseLong(invocation.<String>getArgument(0).substring(TOKEN_PREFIX.length())), Role.ROLE_USER))
			.given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, cartPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence, outboxPersistence
		);
	}

	@DisplayName("진행 중인 주문이 있으면 주문 번호·주문 금액·주문 경로와 주문에 실린 순서의 품목을 받고 결제 번호는 없다")
	@Test
	void getInProgressOrder_whenInProgress_returnsOrder() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		long orderId = created(memberId, "first",
			body(PEAR_PRICE * 3 + APPLE_PRICE * 2, "CART", item(pear, 3), item(apple, 2))).get("orderId").asLong();

		JsonNode order = inProgressOrder(memberId);

		assertThat(order.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(order.get("totalPrice").asLong()).isEqualTo(PEAR_PRICE * 3 + APPLE_PRICE * 2);
		assertThat(order.get("orderSource").asText()).isEqualTo("CART");
		assertThat(order.has("pendingPaymentNumber")).isFalse();
		JsonNode items = order.get("items");
		assertThat(items).hasSize(2);
		assertItem(items.get(0), pear, "배", PEAR_PRICE, 3);
		assertItem(items.get(1), apple, "사과", APPLE_PRICE, 2);
	}

	@DisplayName("결제 대기인 시도만 있으면 결제를 확인 중이 아니라 진행 중인 주문에 결제 번호가 없다")
	@Test
	void getInProgressOrder_whenOnlyReadyPayment_returnsOrderWithoutPaymentNumber() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = created(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		startPayment(memberId, orderId);

		JsonNode order = inProgressOrder(memberId);

		assertThat(order.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(order.has("pendingPaymentNumber")).isFalse();
	}

	@DisplayName("결제를 확인 중인 주문은 만료 시점이 지나도 진행 중인 주문이고 그 결제 번호를 함께 받는다")
	@Test
	void getInProgressOrder_whenPaymentPendingPastDeadline_returnsOrderWithPaymentNumber() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = created(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		Payment pending = markApprovalCalled(startedPayment(memberId, orderId));
		movePastDeadline(orderId);

		JsonNode order = inProgressOrder(memberId);

		assertThat(order.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(order.get("totalPrice").asLong()).isEqualTo(APPLE_PRICE);
		assertThat(order.get("pendingPaymentNumber").asText()).isEqualTo(pending.getPaymentNumber());
	}

	@DisplayName("결제 완료, 결제 뒤 모두 취소, 주문 만료로 취소, 만료 시점이 지났고 확인 중인 결제가 없는 주문만 있으면 order가 null이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"결제 완료", "결제 뒤 모두 취소", "주문 만료로 취소", "만료 시점이 지났고 아직 취소되지 않음"})
	void getInProgressOrder_whenOnlyFinishedOrExpiredOrder_returnsNull(String description) throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = created(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		switch (description) {
			case "결제 완료" -> pay(memberId, orderId);
			case "결제 뒤 모두 취소" -> {
				pay(memberId, orderId);
				cancel(memberId, orderId);
			}
			case "주문 만료로 취소" -> {
				startPayment(memberId, orderId);
				movePastDeadline(orderId);
				assertThat(expireOrderService.expireOrder(orderId, LocalDateTime.now())).isTrue();
			}
			default -> {
				startPayment(memberId, orderId);
				movePastDeadline(orderId);
			}
		}

		assertThat(inProgressOrder(memberId).isNull()).isTrue();
	}

	@DisplayName("시계만 결제 기한 뒤로 옮기면 확인 중인 결제가 없는 결제 전 주문을 결제 시작이 거절하고 진행 중인 주문도 없다고 답한다")
	@Test
	void getInProgressOrder_whenOnlyClockPastDeadline_agreesWithPaymentStartRejection() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = created(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		assertThat(inProgressOrder(memberId).get("orderId").asLong()).isEqualTo(orderId);

		clockOffset.set(PAST_DEADLINE);

		JsonNode rejected = perform(paymentStart(memberId, orderId), 409);
		assertThat(rejected.get("code").asText()).isEqualTo("ORDER_NOT_PAYABLE");
		assertThat(inProgressOrder(memberId).isNull()).isTrue();
	}

	@DisplayName("진행 중인 주문으로 결제를 시작·승인하면 주문 금액으로 결제 완료가 되고 재고가 더 줄지 않는다")
	@Test
	void pay_whenContinuingInProgressOrder_completesWithOrderAmount() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		String body = body(APPLE_PRICE * 2, "DIRECT", item(apple, 2));
		created(memberId, "first", body);
		JsonNode order = inProgressOrder(memberId);
		long orderId = order.get("orderId").asLong();

		JsonNode started = startPayment(memberId, orderId);
		JsonNode approved = approve(memberId, started.get("paymentNumber").asText(), started.get("amount").asInt());

		assertThat(started.get("amount").asLong()).isEqualTo(order.get("totalPrice").asLong());
		assertThat(approved.get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(created(memberId, "first", body).get("status").asText()).isEqualTo("PAID");
		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
		assertThat(inProgressOrder(memberId).isNull()).isTrue();
	}

	@DisplayName("다른 회원에게만 진행 중인 주문이 있으면 order가 null이다")
	@Test
	void getInProgressOrder_whenOnlyAnotherMemberHasOrder_returnsNull() throws Exception {
		Long owner = member();
		Long other = member();
		Long apple = product("사과", APPLE_PRICE);
		long ownersOrderId = created(owner, "shared", body(APPLE_PRICE, "DIRECT", item(apple, 1)))
			.get("orderId").asLong();

		assertThat(inProgressOrder(other).isNull()).isTrue();
		assertThat(inProgressOrder(owner).get("orderId").asLong()).isEqualTo(ownersOrderId);
	}

	@DisplayName("로그인하지 않은 진행 중인 주문 조회는 계약의 UNAUTHORIZED로 답한다")
	@Test
	void getInProgressOrder_whenNotLoggedIn_answersUnauthorized() throws Exception {
		JsonNode response = perform(get("/orders/in-progress"), 401);

		assertThat(response.get("code").asText()).isEqualTo("UNAUTHORIZED");
	}

	// ── 헬퍼 ──

	private static void assertItem(JsonNode item, Long productId, String productName, int unitPrice, int quantity) {
		assertThat(item.get("productId").asLong()).isEqualTo(productId);
		assertThat(item.get("productName").asText()).isEqualTo(productName);
		assertThat(item.get("unitPrice").asLong()).isEqualTo(unitPrice);
		assertThat(item.get("quantity").asInt()).isEqualTo(quantity);
	}

	/** 진행 중인 주문 조회 응답의 {@code order}. 없으면 JSON null 노드다 */
	private JsonNode inProgressOrder(Long memberId) throws Exception {
		JsonNode response = perform(get("/orders/in-progress").header("Authorization", token(memberId)), 200);
		assertThat(response.get("code").asText()).isEqualTo("SUCCESS");
		assertThat(response.get("data").has("order")).isTrue();
		return response.get("data").get("order");
	}

	/** 결제를 시작해 결제 대기인 시도를 만든다 */
	private Payment startedPayment(Long memberId, long orderId) throws Exception {
		String paymentNumber = startPayment(memberId, orderId).get("paymentNumber").asText();
		return paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow();
	}

	/** 승인 직전 쓰기를 커밋해 시도를 확인 중으로 만든다 */
	private Payment markApprovalCalled(Payment payment) {
		return paymentService.markInProgress(payment.getId(), "pk-" + payment.getPaymentNumber(), LocalDateTime.now());
	}

	/** 주문을 만든 시각을 지금 만료 시점이 지나도록 옮긴다 */
	private void movePastDeadline(long orderId) {
		orderPersistence.moveCreatedAt(orderId, orderPaymentDeadline.latestExpiredCreatedAt(LocalDateTime.now()));
	}

	private static String body(long expectedAmount, String orderSource, String... items) {
		return "{\"items\": [" + String.join(", ", items) + "], \"expectedAmount\": " + expectedAmount
			+ ", \"orderSource\": \"" + orderSource + "\"}";
	}

	private static String item(Long productId, int quantity) {
		return "{\"productId\": " + productId + ", \"quantity\": " + quantity + "}";
	}

	private JsonNode created(Long memberId, String idempotencyKey, String body) throws Exception {
		return perform(post("/orders")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body), 201).get("data");
	}

	private JsonNode startPayment(Long memberId, long orderId) throws Exception {
		return perform(paymentStart(memberId, orderId), 200).get("data");
	}

	private static MockHttpServletRequestBuilder paymentStart(Long memberId, long orderId) {
		return post("/payments")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "pay-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}");
	}

	private JsonNode approve(Long memberId, String paymentNumber, int amount) throws Exception {
		return perform(post("/payments/" + paymentNumber + "/approve")
			.header("Authorization", token(memberId))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"pk-" + paymentNumber + "\", \"amount\": " + amount + "}"), 200).get("data");
	}

	private void pay(Long memberId, long orderId) throws Exception {
		JsonNode started = startPayment(memberId, orderId);
		approve(memberId, started.get("paymentNumber").asText(), started.get("amount").asInt());
	}

	/** 결제 완료 주문의 남은 수량을 모두 취소한다 */
	private void cancel(Long memberId, long orderId) throws Exception {
		perform(post("/orders/" + orderId + "/cancel")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "cancel-" + UUID.randomUUID()), 200);
	}

	private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		var response = mockMvc.perform(request).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}

	/** 상품 조회에 보이는 재고 */
	private int stockOf(Long productId) throws Exception {
		return perform(get("/products/" + productId), 200).get("data").get("stockQuantity").asInt();
	}

	private static String token(Long memberId) {
		return "Bearer " + TOKEN_PREFIX + memberId;
	}

	private Long member() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("in-progress-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u-" + suffix.substring(0, 5)))).getId();
	}

	private Long product(String name, int price) {
		Long productId = productPersistence.save(Product.create(name, price, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, STOCK));
		return productId;
	}
}
