package com.commerce.order.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDateTime;
import java.util.UUID;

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
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentStatus;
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
 * 기존 주문 포기를 실제 DB 위에서 HTTP로 보내, 응답과 그 뒤의 재고·진행 중인 주문·결제 시도를 본다. 재고는 상품
 * 조회로 보고, 결제사는 테스트용 결제사가 맡아 승인 호출을 센다.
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
class OrderAbandonApiIntegrationTest {

	private static final String TOKEN_PREFIX = "member-";
	private static final int APPLE_PRICE = 10_000;
	private static final int PEAR_PRICE = 3_000;
	private static final int STOCK = 100;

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

	private FakePaymentGateway pg;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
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

	@DisplayName("포기하면 취소를 받고 곧바로 조회한 재고가 주문 수량만큼 돌아와 있으며 진행 중인 주문이 없다")
	@Test
	void abandon_whenInProgress_cancelsAndRestoresStockImmediately() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		Long pear = product("배", PEAR_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first",
			body(PEAR_PRICE * 3 + APPLE_PRICE * 2, "CART", item(pear, 3), item(apple, 2)));
		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
		assertThat(stockOf(pear)).isEqualTo(STOCK - 3);

		JsonNode abandoned = abandon(memberId, orderId);

		assertThat(abandoned.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(abandoned.get("status").asText()).isEqualTo("CANCELED");
		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertThat(stockOf(pear)).isEqualTo(STOCK);
		assertThat(inProgressOrder(memberId).isNull()).isTrue();
	}

	@DisplayName("마지막 재고를 가진 주문을 포기하면 이어서 새 주문이 만들어진다")
	@Test
	void abandon_whenOrderHeldLastStock_letsNewOrderBeCreated() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, 2);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)));
		assertThat(stockOf(apple)).isZero();

		abandon(memberId, orderId);
		JsonNode recreated = created(memberId, "second", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)));

		assertThat(recreated.get("orderId").asLong()).isNotEqualTo(orderId);
		assertThat(recreated.get("status").asText()).isEqualTo("INIT");
		assertThat(stockOf(apple)).isZero();
		assertThat(inProgressOrder(memberId).get("orderId").asLong()).isEqualTo(recreated.get("orderId").asLong());
	}

	@DisplayName("결제 대기인 시도가 있는 주문을 포기하면 그 시도가 결제 상태 조회에서 중단이고, 그 시도의 승인 요청은 "
		+ "ORDER_NOT_PAYABLE이며 결제사 승인 호출이 없다")
	@Test
	void abandon_whenReadyPayment_closesAttemptAndApprovalIsNotPayable() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		JsonNode started = startPayment(memberId, orderId);
		String paymentNumber = started.get("paymentNumber").asText();

		abandon(memberId, orderId);

		assertThat(paymentView(memberId, paymentNumber).get("status").asText()).isEqualTo("EXPIRED");
		Payment closed = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_ABANDONED);

		JsonNode rejected = perform(approveRequest(memberId, paymentNumber, APPLE_PRICE), 409);

		assertThat(rejected.get("code").asText()).isEqualTo("ORDER_NOT_PAYABLE");
		assertThat(pg.approveCalls()).isZero();
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.CANCELED);
		assertThat(stockOf(apple)).isEqualTo(STOCK);
	}

	@DisplayName("이미 포기한 주문에 다시 포기를 보내면 취소를 받고 재고는 한 번만 돌아와 있다")
	@Test
	void abandon_whenAlreadyAbandoned_answersCanceledAndRestoresOnce() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE * 3, "DIRECT", item(apple, 3)));
		abandon(memberId, orderId);

		JsonNode again = abandon(memberId, orderId);

		assertThat(again.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(again.get("status").asText()).isEqualTo("CANCELED");
		assertThat(stockOf(apple)).isEqualTo(STOCK);
	}

	@DisplayName("주문 만료나 결제 뒤 모두 취소로 이미 취소인 주문을 포기하면 취소를 받고 재고를 바꾸지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"주문 만료로 취소", "결제 뒤 모두 취소"})
	void abandon_whenCanceledOtherwise_answersCanceledWithoutStockChange(String description) throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		if (description.equals("주문 만료로 취소")) {
			movePastDeadline(orderId);
			assertThat(expireOrderService.expireOrder(orderId, LocalDateTime.now())).isTrue();
		} else {
			pay(memberId, orderId);
			cancelPaid(memberId, orderId);
		}
		int stockBefore = stockOf(apple);

		JsonNode abandoned = abandon(memberId, orderId);

		assertThat(abandoned.get("status").asText()).isEqualTo("CANCELED");
		assertThat(stockOf(apple)).isEqualTo(stockBefore);
	}

	@DisplayName("만료 시점이 지났어도 결제를 확인 중인 주문의 포기는 PAYMENT_RESULT_PENDING이고 주문·재고·시도가 그대로다")
	@Test
	void abandon_whenPaymentPendingPastDeadline_answersResultPending() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		Payment pending = markApprovalCalled(startedPayment(memberId, orderId));
		movePastDeadline(orderId);

		JsonNode rejected = perform(abandonRequest(memberId, String.valueOf(orderId)), 409);

		assertThat(rejected.get("code").asText()).isEqualTo("PAYMENT_RESULT_PENDING");
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.INIT);
		assertThat(paymentPersistence.findByPaymentNumber(pending.getPaymentNumber()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
		assertThat(inProgressOrder(memberId).get("orderId").asLong()).isEqualTo(orderId);
	}

	@DisplayName("결제 완료 주문의 포기는 ORDER_ALREADY_PAID이고 주문과 재고가 그대로다")
	@Test
	void abandon_whenPaid_answersAlreadyPaid() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		pay(memberId, orderId);

		JsonNode rejected = perform(abandonRequest(memberId, String.valueOf(orderId)), 409);

		assertThat(rejected.get("code").asText()).isEqualTo("ORDER_ALREADY_PAID");
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.PAID);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("남의 진행 중·결제 완료·취소 주문과 없는 주문의 포기는 모두 ORDER_NOT_FOUND이고 그 주문과 재고가 그대로다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"진행 중", "결제 완료", "취소", "없는 주문"})
	void abandon_whenNotOwnOrder_answersNotFound(String description) throws Exception {
		Long owner = member();
		Long other = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(owner, "owner", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		switch (description) {
			case "결제 완료" -> pay(owner, orderId);
			case "취소" -> abandon(owner, orderId);
			default -> {
			}
		}
		OrderStatus statusBefore = orderPersistence.getOrderStatusById(orderId);
		int stockBefore = stockOf(apple);
		String target = description.equals("없는 주문") ? String.valueOf(orderId + 1_000) : String.valueOf(orderId);

		JsonNode rejected = perform(abandonRequest(other, target), 404);

		assertThat(rejected.get("code").asText()).isEqualTo("ORDER_NOT_FOUND");
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(statusBefore);
		assertThat(stockOf(apple)).isEqualTo(stockBefore);
	}

	@DisplayName("로그인하지 않은 포기는 UNAUTHORIZED이고 주문과 재고가 그대로다")
	@Test
	void abandon_whenNotLoggedIn_answersUnauthorized() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long orderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));

		JsonNode rejected = perform(post("/orders/" + orderId + "/abandon"), 401);

		assertThat(rejected.get("code").asText()).isEqualTo("UNAUTHORIZED");
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.INIT);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("포기 경로의 주문 번호가 양의 정수가 아니면 INVALID_REQUEST이고 진행 중인 주문과 재고가 그대로다")
	@ParameterizedTest(name = "orderId={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
	void abandon_whenOrderIdNotPositiveInteger_answersInvalidRequest(String orderId) throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE, STOCK);
		long inProgressOrderId = createdOrderId(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1)));

		JsonNode rejected = perform(abandonRequest(memberId, orderId), 400);

		assertThat(rejected.get("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(inProgressOrder(memberId).get("orderId").asLong()).isEqualTo(inProgressOrderId);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	// ── 헬퍼 ──

	private JsonNode abandon(Long memberId, long orderId) throws Exception {
		JsonNode response = perform(abandonRequest(memberId, String.valueOf(orderId)), 200);
		assertThat(response.get("code").asText()).isEqualTo("SUCCESS");
		return response.get("data");
	}

	private static MockHttpServletRequestBuilder abandonRequest(Long memberId, String orderId) {
		return post("/orders/" + orderId + "/abandon").header("Authorization", token(memberId));
	}

	/** 진행 중인 주문 조회 응답의 {@code order}. 없으면 JSON null 노드다 */
	private JsonNode inProgressOrder(Long memberId) throws Exception {
		return perform(get("/orders/in-progress").header("Authorization", token(memberId)), 200)
			.get("data").get("order");
	}

	private JsonNode paymentView(Long memberId, String paymentNumber) throws Exception {
		return perform(get("/payments/" + paymentNumber).header("Authorization", token(memberId)), 200).get("data");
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

	private long createdOrderId(Long memberId, String idempotencyKey, String body) throws Exception {
		return created(memberId, idempotencyKey, body).get("orderId").asLong();
	}

	private JsonNode created(Long memberId, String idempotencyKey, String body) throws Exception {
		return perform(post("/orders")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body), 201).get("data");
	}

	private JsonNode startPayment(Long memberId, long orderId) throws Exception {
		return perform(post("/payments")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "pay-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}"), 200).get("data");
	}

	private static MockHttpServletRequestBuilder approveRequest(Long memberId, String paymentNumber, int amount) {
		return post("/payments/" + paymentNumber + "/approve")
			.header("Authorization", token(memberId))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"pk-" + paymentNumber + "\", \"amount\": " + amount + "}");
	}

	private void pay(Long memberId, long orderId) throws Exception {
		JsonNode started = startPayment(memberId, orderId);
		perform(approveRequest(memberId, started.get("paymentNumber").asText(), started.get("amount").asInt()), 200);
	}

	/** 결제 완료 주문의 남은 수량을 모두 취소한다 */
	private void cancelPaid(Long memberId, long orderId) throws Exception {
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
			MemberEmail.from("abandon-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u-" + suffix.substring(0, 5)))).getId();
	}

	private Long product(String name, int price, int stock) {
		Long productId = productPersistence.save(Product.create(name, price, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, stock));
		return productId;
	}
}
