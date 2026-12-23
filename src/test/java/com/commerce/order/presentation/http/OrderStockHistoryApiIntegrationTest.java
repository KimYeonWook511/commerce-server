package com.commerce.order.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willDoNothing;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.domain.OutboxEvent;
import com.commerce.outbox.infrastructure.messaging.OutboxRelayMessage;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.outbox.stock.presentation.consumer.StockRestoreKafkaEventConsumer;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.service.CheckStockService;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 주문 생성·만료·포기·취소가 바꾼 재고가 이력으로 남는지, 이력 저장이 실패하면 주문까지 함께 롤백되는지를 실제 DB
 * 위에서 본다. 주문과 운영자의 요청은 HTTP로 보내고, 재고 복구 메시지는 Kafka를 거치지 않고 consumer에 메시지 본문을
 * 바로 넘긴다.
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
	OutboxPersistenceTestSupport.class
})
class OrderStockHistoryApiIntegrationTest {

	private static final String MEMBER_TOKEN = "member-";
	private static final String OPERATOR_TOKEN = "operator-";
	private static final int PRICE = 10_000;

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

	/** 이력 저장 실패를 만들려고 감싼다 */
	@MockitoSpyBean
	private StockHistoryRepository stockHistoryRepository;

	/** 품절을 먼저 거르는 확인을 지나 잠금을 쥔 차감에서 모자라게 하려고 감싼다 */
	@MockitoSpyBean
	private CheckStockService checkStockService;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private StockRestoreKafkaEventConsumer stockRestoreConsumer;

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
		// 토큰 "member-<회원 번호>"는 회원, "operator-<회원 번호>"는 운영자의 로그인으로 받는다.
		willAnswer(invocation -> {
			String token = invocation.getArgument(0);
			return token.startsWith(OPERATOR_TOKEN)
				? new AuthenticationContext(Long.parseLong(token.substring(OPERATOR_TOKEN.length())), Role.ROLE_ADMIN)
				: new AuthenticationContext(Long.parseLong(token.substring(MEMBER_TOKEN.length())), Role.ROLE_USER);
		}).given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, memberPersistence, productPersistence,
			orderPersistence, stockPersistence, outboxPersistence
		);
	}

	// ── 이력에 남는 변경 ─────────────────────────────────────────────

	@DisplayName("입고, 주문 생성, 주문 만료, 주문 생성, 기존 주문 포기, 주문 생성, 주문 취소가 차례로 일어나면 이력 일곱 줄이 최신순으로 오고, 주문 사유의 줄에 그 주문 번호가 있으며, 다시 조회해도 같다")
	@Test
	void getHistories_whenOperatorAndOrdersChangeStock_returnsSevenLinesInOrder() throws Exception {
		Long operator = member();
		Long buyer = member();
		Long shirt = product(0);

		perform(OPERATOR_TOKEN + operator, post("/admin/products/" + shirt + "/stock/increase")
			.header("Idempotency-Key", "inbound")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\": \"INBOUND\", \"quantity\": 10}"), 200);
		long expired = order(buyer, "expired", item(shirt, 2));
		expire(expired);
		consumeStockRestoreMessages();
		long abandoned = order(buyer, "abandoned", item(shirt, 3));
		perform(buyerToken(buyer), abandon(abandoned), 200);
		long canceled = order(buyer, "canceled", item(shirt, 1));
		pay(buyer, canceled);
		perform(buyerToken(buyer), cancel(canceled, "cancel", null), 200);

		JsonNode page = historiesPage(operator, shirt);

		assertThat(page.get("totalCount").asLong()).isEqualTo(7);
		List<JsonNode> histories = StreamSupport.stream(page.get("histories").spliterator(), false).toList();
		assertThat(histories)
			.extracting(line -> line.get("reason").asText(), line -> line.get("changeQuantity").asInt(),
				line -> line.get("stockQuantity").asInt(),
				line -> line.get("orderId").isNull() ? null : line.get("orderId").asLong())
			.containsExactly(
				tuple("ORDER_CANCELED", 1, 10, canceled),
				tuple("ORDER_CREATED", -1, 9, canceled),
				tuple("ORDER_ABANDONED", 3, 10, abandoned),
				tuple("ORDER_CREATED", -3, 7, abandoned),
				tuple("ORDER_EXPIRED", 2, 10, expired),
				tuple("ORDER_CREATED", -2, 8, expired),
				tuple("INBOUND", 10, 10, null));
		assertThat(histories.subList(0, 6)).allSatisfy(line -> {
			assertThat(line.get("operator").isNull()).isTrue();
			assertThat(line.get("memo").isNull()).isTrue();
		});
		assertThat(historiesPage(operator, shirt)).isEqualTo(page);
	}

	@DisplayName("상품이 둘인 주문은 상품마다 이력이 하나씩 남고, 같은 주문 멱등 키로 다시 보내도 이력이 늘지 않는다")
	@Test
	void createOrder_whenTwoProductsAndRepeated_leavesOneHistoryPerProduct() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		Long pants = product(10);

		long orderId = order(buyer, "two-products", item(pants, 3), item(shirt, 2));
		assertThat(order(buyer, "two-products", item(pants, 3), item(shirt, 2))).isEqualTo(orderId);

		assertHistories(shirt, 8, history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
		assertHistories(pants, 7, history(StockChangeReason.ORDER_CREATED, -3, 7, orderId));
	}

	@DisplayName("상품이 둘인 주문에서 둘째 상품의 재고가 모자라 거부되면 어느 상품에도 이력이 남지 않고 재고가 그대로다")
	@Test
	void createOrder_whenSecondProductShort_leavesNoHistory() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		Long pants = product(1);

		assertCode(perform(buyerToken(buyer), createOrder("short", item(shirt, 2), item(pants, 2)), 409),
			"ORDER_OUT_OF_STOCK");
		// 먼저 거르는 확인을 지나면 셔츠를 줄이고 이력까지 저장한 뒤 바지에서 모자란다.
		willDoNothing().given(checkStockService).ensureAvailable(anyLong(), anyInt());
		assertCode(perform(buyerToken(buyer), createOrder("short", item(shirt, 2), item(pants, 2)), 409),
			"ORDER_OUT_OF_STOCK");

		assertHistories(shirt, 10);
		assertHistories(pants, 1);
		assertThat(orderPersistence.count()).isZero();
	}

	@DisplayName("셔츠 3개 주문을 1개, 2개로 나눠 취소하면 주문 취소 이력이 두 줄이고, 같은 취소 멱등 키로 다시 보내도 늘지 않는다")
	@Test
	void cancel_whenSplitAndRepeated_leavesOneHistoryPerCancel() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		long orderId = order(buyer, "split", item(shirt, 3));
		pay(buyer, orderId);
		Long orderItemId = orderPersistence.findItemIds(orderId).getFirst();
		String one = "{\"items\": [{\"orderItemId\": " + orderItemId + ", \"quantity\": 1}]}";
		String two = "{\"items\": [{\"orderItemId\": " + orderItemId + ", \"quantity\": 2}]}";

		perform(buyerToken(buyer), cancel(orderId, "cancel-1", one), 200);
		perform(buyerToken(buyer), cancel(orderId, "cancel-2", two), 200);
		perform(buyerToken(buyer), cancel(orderId, "cancel-1", one), 200);
		perform(buyerToken(buyer), cancel(orderId, "cancel-2", two), 200);

		assertHistories(shirt, 10,
			history(StockChangeReason.ORDER_CANCELED, 2, 10, orderId),
			history(StockChangeReason.ORDER_CANCELED, 1, 8, orderId),
			history(StockChangeReason.ORDER_CREATED, -3, 7, orderId));
	}

	@DisplayName("삭제한 상품의 주문이 취소·만료·포기돼도 재고가 돌아오고 이력이 남는다")
	@Test
	void restoreStock_whenProductDeleted_leavesHistory() throws Exception {
		Long cancelingBuyer = member();
		Long expiringBuyer = member();
		Long abandoningBuyer = member();
		Long shirt = product(10);
		long canceled = order(cancelingBuyer, "canceled", item(shirt, 1));
		pay(cancelingBuyer, canceled);
		long expired = order(expiringBuyer, "expired", item(shirt, 2));
		long abandoned = order(abandoningBuyer, "abandoned", item(shirt, 3));
		perform(OPERATOR_TOKEN + member(), delete("/admin/products/" + shirt), 200);

		perform(buyerToken(cancelingBuyer), cancel(canceled, "cancel", null), 200);
		expire(expired);
		consumeStockRestoreMessages();
		perform(buyerToken(abandoningBuyer), abandon(abandoned), 200);

		assertHistories(shirt, 10,
			history(StockChangeReason.ORDER_ABANDONED, 3, 10, abandoned),
			history(StockChangeReason.ORDER_EXPIRED, 2, 7, expired),
			history(StockChangeReason.ORDER_CANCELED, 1, 5, canceled),
			history(StockChangeReason.ORDER_CREATED, -3, 4, abandoned),
			history(StockChangeReason.ORDER_CREATED, -2, 7, expired),
			history(StockChangeReason.ORDER_CREATED, -1, 9, canceled));
	}

	// ── 재고 복구 메시지 ─────────────────────────────────────────────

	@DisplayName("이력을 남기기 전에 만들어진 재고 복구 메시지를 처리해도 재고가 돌아오고 주문 만료 이력에 주문 번호가 있으며, 같은 메시지가 다시 와도 한 번만 반영된다")
	@Test
	void consume_whenMessageCreatedBeforeHistory_restoresOnceWithOrderId() {
		Long shirt = product(8);
		String message = """
			{"eventId":"01JFMB3S4T5V6W7X8Y9ZABCDEF","eventType":"STOCK_RESTORE_REQUESTED","aggregateType":"ORDER",\
			"aggregateId":77,"payload":"{\\"orderId\\":77,\\"items\\":[{\\"productId\\":%d,\\"quantity\\":2}]}",\
			"occurredAt":"2026-12-20T10:00:00"}""".formatted(shirt);

		stockRestoreConsumer.consume(message);
		stockRestoreConsumer.consume(message);

		assertHistories(shirt, 10, history(StockChangeReason.ORDER_EXPIRED, 2, 10, 77L));
	}

	// ── 이력 저장 실패 ─────────────────────────────────────────────

	@DisplayName("주문 생성에서 둘째 상품의 이력 저장이 실패하면 주문과 두 상품의 재고·이력이 모두 롤백되고, 같은 주문 멱등 키로 다시 보내면 한 번 만들어진다")
	@Test
	void createOrder_whenHistorySaveFails_rollsBackOrderAndStock() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		Long pants = product(10);
		failFirstHistorySaveOf(pants);

		assertCode(perform(buyerToken(buyer), createOrder("fails", item(shirt, 2), item(pants, 3)), 500),
			"INTERNAL_ERROR");

		assertThat(orderPersistence.count()).isZero();
		assertHistories(shirt, 10);
		assertHistories(pants, 10);

		long orderId = order(buyer, "fails", item(shirt, 2), item(pants, 3));
		assertHistories(shirt, 8, history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
		assertHistories(pants, 7, history(StockChangeReason.ORDER_CREATED, -3, 7, orderId));
	}

	@DisplayName("주문 취소에서 이력 저장이 실패하면 주문·환불·재고가 모두 롤백되어 결제사를 부르지 않고, 같은 취소 멱등 키로 다시 보내면 한 번 취소된다")
	@Test
	void cancel_whenHistorySaveFails_rollsBackOrderRefundAndStock() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		long orderId = order(buyer, "cancel-fails", item(shirt, 2));
		pay(buyer, orderId);
		failFirstHistorySaveOf(shirt);

		assertCode(perform(buyerToken(buyer), cancel(orderId, "cancel", null), 500), "INTERNAL_ERROR");

		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.PAID);
		assertThat(orderPersistence.countCancellations()).isZero();
		assertThat(refundPersistence.findAll()).isEmpty();
		assertThat(paymentPersistence.findAll()).singleElement()
			.satisfies(payment -> assertThat(payment.getRefundOpenedAmount()).isZero());
		assertThat(pg.cancelCalls()).isZero();
		assertHistories(shirt, 8, history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));

		perform(buyerToken(buyer), cancel(orderId, "cancel", null), 200);
		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.CANCELED);
		assertHistories(shirt, 10,
			history(StockChangeReason.ORDER_CANCELED, 2, 10, orderId),
			history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
	}

	@DisplayName("기존 주문 포기에서 이력 저장이 실패하면 주문·결제 시도·재고가 모두 롤백되고, 다시 포기하면 한 번 돌아온다")
	@Test
	void abandon_whenHistorySaveFails_rollsBackOrderPaymentAndStock() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		long orderId = order(buyer, "abandon-fails", item(shirt, 2));
		startPayment(buyer, orderId);
		failFirstHistorySaveOf(shirt);

		assertCode(perform(buyerToken(buyer), abandon(orderId), 500), "INTERNAL_ERROR");

		assertThat(orderPersistence.getOrderStatusById(orderId)).isEqualTo(OrderStatus.INIT);
		assertThat(orderPersistence.findInProgressOrderId(buyer)).contains(orderId);
		assertThat(paymentPersistence.findAll()).extracting(Payment::getStatus).containsExactly(PaymentStatus.READY);
		assertHistories(shirt, 8, history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));

		perform(buyerToken(buyer), abandon(orderId), 200);
		assertHistories(shirt, 10,
			history(StockChangeReason.ORDER_ABANDONED, 2, 10, orderId),
			history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
	}

	@DisplayName("상품이 둘인 재고 복구 메시지에서 둘째 상품의 이력 저장이 실패하면 두 상품의 재고·이력과 처리 기록이 그대로고, 다시 처리하면 상품마다 한 번만 돌아온다")
	@Test
	void consume_whenSecondHistorySaveFails_rollsBackAllAndRestoresOnceOnRetry() throws Exception {
		Long buyer = member();
		Long shirt = product(10);
		Long pants = product(10);
		long orderId = order(buyer, "expire-fails", item(shirt, 2), item(pants, 3));
		expire(orderId);
		failFirstHistorySaveOf(pants);

		assertThatThrownBy(this::consumeStockRestoreMessages).isInstanceOf(DataAccessResourceFailureException.class);

		assertThat(outboxPersistence.countProcessedEvents()).isZero();
		assertHistories(shirt, 8, history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
		assertHistories(pants, 7, history(StockChangeReason.ORDER_CREATED, -3, 7, orderId));

		consumeStockRestoreMessages();
		consumeStockRestoreMessages();
		assertThat(outboxPersistence.countProcessedEvents()).isEqualTo(1);
		assertHistories(shirt, 10,
			history(StockChangeReason.ORDER_EXPIRED, 2, 10, orderId),
			history(StockChangeReason.ORDER_CREATED, -2, 8, orderId));
		assertHistories(pants, 10,
			history(StockChangeReason.ORDER_EXPIRED, 3, 10, orderId),
			history(StockChangeReason.ORDER_CREATED, -3, 7, orderId));
	}

	// ── 확인 ─────────────────────────────────────────────

	/** 저장된 재고 수량과 최신순 이력을 본다. 삭제한 상품은 API로 볼 수 없어 저장된 값을 읽는다 */
	private void assertHistories(Long productId, int stockQuantity, Tuple... histories) {
		assertThat(stockPersistence.findByProductId(productId).orElseThrow().getQuantity()).isEqualTo(stockQuantity);
		assertThat(stockPersistence.findHistories(productId))
			.extracting(StockHistory::getReason, StockHistory::getQuantityChange, StockHistory::getStockQuantity,
				StockHistory::getOrderId)
			.containsExactly(histories);
	}

	private static Tuple history(StockChangeReason reason, int quantityChange, int stockQuantity, long orderId) {
		return tuple(reason, quantityChange, stockQuantity, orderId);
	}

	private static void assertCode(JsonNode response, String code) {
		assertThat(response.get("code").asText()).isEqualTo(code);
	}

	private JsonNode historiesPage(Long operatorId, Long productId) throws Exception {
		return perform(OPERATOR_TOKEN + operatorId, get("/admin/products/" + productId + "/stock/histories"), 200)
			.get("data");
	}

	// ── 일으키기 ─────────────────────────────────────────────

	/** 그 상품의 다음 이력 저장 한 번을, 실제로 저장한 뒤 실패로 끝낸다 */
	private void failFirstHistorySaveOf(Long productId) {
		willAnswer(invocation -> {
			invocation.callRealMethod();
			throw new DataAccessResourceFailureException("stock history save failed");
		}).willCallRealMethod().given(stockHistoryRepository)
			.save(argThat(history -> history != null && history.getProductId().equals(productId)));
	}

	private long order(Long memberId, String idempotencyKey, Item... items) throws Exception {
		return perform(buyerToken(memberId), createOrder(idempotencyKey, items), 201)
			.get("data").get("orderId").asLong();
	}

	private static MockHttpServletRequestBuilder createOrder(String idempotencyKey, Item... items) {
		List<String> lines = List.of(items).stream()
			.map(item -> "{\"productId\": " + item.productId() + ", \"quantity\": " + item.quantity() + "}")
			.toList();
		int expectedAmount = List.of(items).stream().mapToInt(item -> item.quantity() * PRICE).sum();
		return post("/orders")
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"items\": [" + String.join(", ", lines) + "], \"expectedAmount\": " + expectedAmount
				+ ", \"orderSource\": \"DIRECT\"}");
	}

	private static MockHttpServletRequestBuilder abandon(long orderId) {
		return post("/orders/" + orderId + "/abandon");
	}

	private static MockHttpServletRequestBuilder cancel(long orderId, String idempotencyKey, String body) {
		MockHttpServletRequestBuilder request = post("/orders/" + orderId + "/cancel")
			.header("Idempotency-Key", idempotencyKey);
		return body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private JsonNode startPayment(Long memberId, long orderId) throws Exception {
		return perform(buyerToken(memberId), post("/payments")
			.header("Idempotency-Key", "pay-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}"), 200).get("data");
	}

	private void pay(Long memberId, long orderId) throws Exception {
		JsonNode started = startPayment(memberId, orderId);
		String paymentNumber = started.get("paymentNumber").asText();
		perform(buyerToken(memberId), post("/payments/" + paymentNumber + "/approve")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"pk-" + paymentNumber + "\", \"amount\": " + started.get("amount") + "}"), 200);
	}

	/** 만료 시점이 지난 주문으로 만들어 만료한다. 재고는 뒤에 재고 복구 메시지로 돌아온다 */
	private void expire(long orderId) {
		orderPersistence.moveCreatedAt(orderId, orderPaymentDeadline.latestExpiredCreatedAt(LocalDateTime.now()));
		assertThat(expireOrderService.expireOrder(orderId, LocalDateTime.now())).isTrue();
	}

	/** 쌓인 재고 복구 이벤트를 relay가 보내는 메시지 모양으로 만들어 모두 consumer에 넘긴다 */
	private void consumeStockRestoreMessages() throws Exception {
		for (OutboxEvent event : outboxPersistence.findAll()) {
			stockRestoreConsumer.consume(objectMapper.writeValueAsString(OutboxRelayMessage.builder()
				.eventId(event.getEventId())
				.eventType(event.getEventType())
				.aggregateType(event.getAggregateType())
				.aggregateId(event.getAggregateId())
				.payload(event.getPayload())
				.occurredAt(event.getCreatedAt())
				.build()));
		}
	}

	private JsonNode perform(String token, MockHttpServletRequestBuilder request, int expectedStatus)
		throws Exception {
		var response = mockMvc.perform(request.header("Authorization", "Bearer " + token)).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}

	// ── 준비 ─────────────────────────────────────────────

	private record Item(Long productId, int quantity) {
	}

	private static Item item(Long productId, int quantity) {
		return new Item(productId, quantity);
	}

	private static String buyerToken(Long memberId) {
		return MEMBER_TOKEN + memberId;
	}

	private Long member() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("stock-history-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u" + suffix))).getId();
	}

	private Long product(int stockQuantity) {
		Long productId = productPersistence.save(
			Product.create("product", PRICE, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, stockQuantity));
		return productId;
	}
}
