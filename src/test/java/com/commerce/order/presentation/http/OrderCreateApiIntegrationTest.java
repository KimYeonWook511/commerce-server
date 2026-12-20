package com.commerce.order.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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

import com.commerce.cart.domain.CartItem;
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
import com.commerce.outbox.domain.OutboxEvent;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.outbox.stock.application.dto.StockRestoreConsumeCommand;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxConsumeService;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 주문 생성 API를 실제 DB 위에서 HTTP로 보내 계약의 판정 순서·오류 코드·응답 값을 본다. 거부된 요청이 주문과 재고를
 * 바꾸지 않는지는 그 커밋 경계를 지나야 드러나므로 대역으로 대신하지 않는다.
 *
 * <p>주문 상태와 주문 금액은 같은 주문 멱등 키로 다시 보낸 주문 생성의 응답으로, 재고는 상품 조회로 본다. 상품 조회에
 * 보이지 않는 상품(삭제됨, 판매 중지)의 재고는 재고 테이블을 읽는다. 진행 중인 주문은 진행 중인 주문 조회로 보고,
 * 그 회원의 진행 중 자리를 쥔 주문도 함께 본다. 결제사는 테스트용 결제사가 맡는다.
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
class OrderCreateApiIntegrationTest {

	private static final String TOKEN_PREFIX = "member-";
	private static final int APPLE_PRICE = 10_000;
	private static final int PEAR_PRICE = 3_000;
	private static final int STOCK = 100;
	private static final long LARGE_TOTAL = 2_970_000_000L;
	private static final long TWO_TO_32 = 1L << 32;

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
	private IncreaseStockService increaseStockService;

	/** 재고 차감이 잠금을 쥔 뒤 모자람이나 오류로 끝나는 것을 만들려고 감싼다 */
	@MockitoSpyBean
	private DecreaseStockService decreaseStockService;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private StockRestoreOutboxConsumeService stockRestoreOutboxConsumeService;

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

	// ── 만들어지는 주문 ─────────────────────────────────────────────

	@DisplayName("본 금액과 함께 주문하면 주문 번호, 같은 주문 금액, 결제 전 상태를 받고 결제 시작 금액이 주문 금액이다")
	@Test
	void createOrder_whenValid_returnsInitOrderAndPaymentStartsWithOrderAmount() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);

		JsonNode data = created(memberId, "first", body(20_000, "DIRECT", item(apple, 2)));

		assertThat(data.get("orderId").asLong()).isPositive();
		assertThat(data.get("totalPrice").asLong()).isEqualTo(20_000);
		assertThat(data.get("status").asText()).isEqualTo("INIT");
		assertThat(startPayment(memberId, data.get("orderId").asLong()).get("amount").asInt()).isEqualTo(20_000);
	}

	@DisplayName("여러 상품을 주문하면 상품마다 주문 수량만큼 재고가 준다")
	@Test
	void createOrder_whenSeveralProducts_decreasesEachStockByOrderedQuantity() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);

		created(memberId, "several", body(2 * APPLE_PRICE + 3 * PEAR_PRICE, "DIRECT", item(apple, 2), item(pear, 3)));

		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
		assertThat(stockOf(pear)).isEqualTo(STOCK - 3);
	}

	@DisplayName("결제 시작을 다시 보내도 재고가 더 줄지 않고, 가격이 바뀐 뒤의 결제 시작 금액도 주문 금액이다")
	@Test
	void startPayment_whenRestartedAfterPriceChange_keepsStockAndOrderAmount() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		long orderId = created(memberId, "restart", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		startPayment(memberId, orderId);

		changeProduct(apple, product -> product.update(product.getName(), APPLE_PRICE * 2, null, null,
			ProductStatus.ON_SALE));
		JsonNode restarted = startPayment(memberId, orderId);

		assertThat(restarted.get("amount").asInt()).isEqualTo(APPLE_PRICE);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("장바구니에 없는 상품을 장바구니 주문으로 보내도 만들어진다")
	@Test
	void createOrder_whenCartOrderOfProductNotInCart_creates() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);

		JsonNode data = created(memberId, "cart-not-in-cart", body(APPLE_PRICE, "CART", item(apple, 1)));

		assertThat(data.get("status").asText()).isEqualTo("INIT");
	}

	@DisplayName("장바구니에 담은 상품을 주문해도 주문 직후 장바구니 조회에 그 상품과 수량이 그대로다")
	@Test
	void createOrder_whenCartProductsOrdered_leavesCartUnchanged() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		cartPersistence.save(CartItem.create(memberId, apple, 2));
		cartPersistence.save(CartItem.create(memberId, pear, 5));

		created(memberId, "cart", body(APPLE_PRICE * 2 + PEAR_PRICE, "CART", item(apple, 2), item(pear, 1)));

		JsonNode items = perform(get("/cart").header("Authorization", token(memberId)), 200).get("data").get("items");
		assertThat(items).extracting(item -> item.get("productId").asLong() + ":" + item.get("quantity").asInt())
			.containsExactlyInAnyOrder(apple + ":2", pear + ":5");
	}

	@DisplayName("수량 1과 99는 재고가 있으면 주문이 만들어진다")
	@ParameterizedTest(name = "수량 {0}")
	@ValueSource(ints = {1, 99})
	void createOrder_whenQuantityAtBounds_creates(int quantity) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);

		created(memberId, "bound-" + quantity, body((long)APPLE_PRICE * quantity, "DIRECT", item(apple, quantity)));

		assertThat(stockOf(apple)).isEqualTo(STOCK - quantity);
	}

	// ── 같은 주문 멱등 키 ─────────────────────────────────────────────

	@DisplayName("응답을 받지 못한 뒤 같은 키로 다시 보내면 처음 주문을 받고 재고가 더 줄지 않는다")
	@Test
	void createOrder_whenResentWithSameKey_returnsFirstOrder() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String body = body(APPLE_PRICE * 2, "DIRECT", item(apple, 2));
		long orderId = created(memberId, "resend", body).get("orderId").asLong();

		JsonNode again = created(memberId, "resend", body);

		assertThat(again.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
		assertThat(orderPersistence.count()).isEqualTo(1);
	}

	@DisplayName("같은 키·같은 내용으로 다시 보내면 그사이 가격·판매 상태가 바뀌었거나 상품 순서가 달라도 같은 주문 번호와 주문 금액을 받는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("changesBetweenResends")
	void createOrder_whenResentAfterChange_returnsSameOrder(String description, Consumer<Product> change)
		throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		long amount = APPLE_PRICE + PEAR_PRICE * 2L;
		JsonNode first = created(memberId, "same", body(amount, "DIRECT", item(apple, 1), item(pear, 2)));
		changeProduct(apple, change);

		JsonNode again = created(memberId, "same", body(amount, "DIRECT", item(pear, 2), item(apple, 1)));

		assertThat(again.get("orderId").asLong()).isEqualTo(first.get("orderId").asLong());
		assertThat(again.get("totalPrice").asLong()).isEqualTo(amount);
		assertThat(storedStockOf(apple)).isEqualTo(STOCK - 1);
		assertThat(storedStockOf(pear)).isEqualTo(STOCK - 2);
	}

	static Stream<Arguments> changesBetweenResends() {
		return Stream.of(
			Arguments.of("변경 없음", (Consumer<Product>)product -> {
			}),
			Arguments.of("가격 인상", (Consumer<Product>)product -> product.update(
				product.getName(), APPLE_PRICE + 1_000, null, null, ProductStatus.ON_SALE)),
			Arguments.of("품절", (Consumer<Product>)product -> product.update(
				product.getName(), APPLE_PRICE, null, null, ProductStatus.SOLD_OUT)),
			Arguments.of("판매 중지", (Consumer<Product>)product -> product.update(
				product.getName(), APPLE_PRICE, null, null, ProductStatus.STOPPED))
		);
	}

	@DisplayName("결제 완료 주문에 묶인 키로 다시 보내면 거부가 아니라 결제 완료 상태로 그 주문을 받는다")
	@Test
	void createOrder_whenKeyBoundToPaidOrder_returnsPaidOrder() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String body = body(APPLE_PRICE * 2, "DIRECT", item(apple, 2));
		long orderId = created(memberId, "paid", body).get("orderId").asLong();
		pay(memberId, orderId);

		JsonNode again = created(memberId, "paid", body);

		assertThat(again.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(again.get("status").asText()).isEqualTo("PAID");
	}

	@DisplayName("모두 취소된 주문에 묶인 키로 다시 보내면 거부가 아니라 취소 상태로 그 주문을 받는다")
	@Test
	void createOrder_whenKeyBoundToCanceledOrder_returnsCanceledOrder() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String body = body(APPLE_PRICE * 2, "DIRECT", item(apple, 2));
		long orderId = created(memberId, "canceled", body).get("orderId").asLong();
		pay(memberId, orderId);
		cancel(memberId, orderId, null);

		JsonNode again = created(memberId, "canceled", body);

		assertThat(again.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(again.get("status").asText()).isEqualTo("CANCELED");
	}

	@DisplayName("묶인 키에 다른 상품·수량·본 금액·주문 경로를 실으면 멱등 키 충돌이고 처음 주문과 재고가 그대로다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("conflictingBodies")
	void createOrder_whenKeyBoundWithDifferentContent_rejectsAsKeyConflict(String description, BodyTemplate template)
		throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		JsonNode first = created(memberId, "bound", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)));

		rejected(memberId, "bound", template.render(apple, pear), 409, "ORDER_IDEMPOTENCY_KEY_CONFLICT");

		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
		assertThat(stockOf(pear)).isEqualTo(STOCK);
		JsonNode again = created(memberId, "bound", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)));
		assertThat(again.get("orderId").asLong()).isEqualTo(first.get("orderId").asLong());
		assertThat(again.get("status").asText()).isEqualTo("INIT");
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertInProgress(memberId, first.get("orderId").asLong());
	}

	static Stream<Arguments> conflictingBodies() {
		return Stream.of(
			Arguments.of("다른 상품", (BodyTemplate)(apple, pear) ->
				body(PEAR_PRICE * 2, "DIRECT", item(pear, 2))),
			Arguments.of("상품 하나 더", (BodyTemplate)(apple, pear) ->
				body(APPLE_PRICE * 2 + PEAR_PRICE, "DIRECT", item(apple, 2), item(pear, 1))),
			Arguments.of("다른 수량", (BodyTemplate)(apple, pear) ->
				body(APPLE_PRICE * 3, "DIRECT", item(apple, 3))),
			Arguments.of("다른 본 금액", (BodyTemplate)(apple, pear) ->
				body(APPLE_PRICE * 2 + 1, "DIRECT", item(apple, 2))),
			Arguments.of("다른 주문 경로", (BodyTemplate)(apple, pear) ->
				body(APPLE_PRICE * 2, "CART", item(apple, 2)))
		);
	}

	@DisplayName("재고 부족으로 거부된 키로 재고가 생긴 뒤 같은 내용을 다시 보내면 주문이 만들어진다")
	@Test
	void createOrder_whenKeyRejectedForStockThenStockArrives_creates() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, 0);
		String body = body(APPLE_PRICE, "DIRECT", item(apple, 1));
		rejected(memberId, "after-restock", body, 409, "ORDER_OUT_OF_STOCK");

		increaseStockService.increase(apple, 1);
		JsonNode data = created(memberId, "after-restock", body);

		assertThat(data.get("status").asText()).isEqualTo("INIT");
		assertThat(stockOf(apple)).isZero();
	}

	@DisplayName("다른 회원의 주문에 묶인 키로 보내면 자기 주문이 새로 만들어지고, 처음 회원이 다시 보내면 처음 주문을 받는다")
	@Test
	void createOrder_whenKeyBoundToAnotherMembersOrder_createsOwnOrder() throws Exception {
		Long owner = member();
		Long other = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String body = body(APPLE_PRICE, "DIRECT", item(apple, 1));
		long ownersOrderId = created(owner, "shared", body).get("orderId").asLong();

		JsonNode othersOrder = created(other, "shared", body);

		assertThat(othersOrder.get("orderId").asLong()).isNotEqualTo(ownersOrderId);
		assertThat(othersOrder.get("status").asText()).isEqualTo("INIT");
		assertThat(created(owner, "shared", body).get("orderId").asLong()).isEqualTo(ownersOrderId);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 2);
	}

	// ── 거부 ─────────────────────────────────────────────

	@DisplayName("재고가 모자라거나 재고 행이 없는 상품이 하나라도 있으면 재고 부족이고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"재고 부족", "재고 행 없음"})
	void createOrder_whenAnyStockShort_rejectsWithoutChange(String description) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = description.equals("재고 부족") ? product(PEAR_PRICE, 2) : productWithoutStock(PEAR_PRICE);

		rejected(memberId, "short", body(APPLE_PRICE + PEAR_PRICE * 3, "DIRECT", item(apple, 1), item(pear, 3)),
			409, "ORDER_OUT_OF_STOCK");

		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertThat(stockPersistence.findByProductId(pear).map(Stock::getQuantity))
			.isEqualTo(description.equals("재고 부족") ? java.util.Optional.of(2) : java.util.Optional.empty());
		assertNothingInProgress(memberId);
	}

	@DisplayName("재고가 남은 품절 상태 상품은 재고 부족이고 아무것도 바뀌지 않는다")
	@Test
	void createOrder_whenSoldOutWithStock_rejectsAsOutOfStock() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		changeProduct(apple, product -> product.update(
			product.getName(), APPLE_PRICE, null, null, ProductStatus.SOLD_OUT));

		rejected(memberId, "sold-out", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_OUT_OF_STOCK");

		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertNothingInProgress(memberId);
	}

	@DisplayName("없는·삭제된·판매 중지 상품이 하나라도 있으면 살 수 없는 상품이고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"없는 상품", "삭제된 상품", "판매 중지 상품"})
	void createOrder_whenAnyProductNotOrderable_rejectsWithoutChange(String description) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long target = switch (description) {
			case "없는 상품" -> apple + 1_000_000;
			case "삭제된 상품" -> changeProduct(product(PEAR_PRICE, STOCK), Product::softDelete);
			default -> changeProduct(product(PEAR_PRICE, STOCK), product -> product.update(
				product.getName(), PEAR_PRICE, null, null, ProductStatus.STOPPED));
		};

		rejected(memberId, "not-orderable", body(APPLE_PRICE + PEAR_PRICE, "DIRECT", item(apple, 1), item(target, 1)),
			409, "ORDER_PRODUCT_NOT_ORDERABLE");

		assertThat(stockOf(apple)).isEqualTo(STOCK);
		if (!description.equals("없는 상품")) {
			assertThat(storedStockOf(target)).isEqualTo(STOCK);
		}
		assertNothingInProgress(memberId);
	}

	@DisplayName("주문서를 연 뒤 가격이 올랐거나 내렸으면 금액이 바뀌었다는 거부이고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "가격 {0}원")
	@ValueSource(ints = {APPLE_PRICE + 500, APPLE_PRICE - 500})
	void createOrder_whenPriceChangedAfterViewing_rejectsAsAmountChanged(int newPrice) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		changeProduct(apple, product -> product.update(product.getName(), newPrice, null, null, ProductStatus.ON_SALE));

		rejected(memberId, "changed", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)), 409, "ORDER_AMOUNT_CHANGED");

		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertNothingInProgress(memberId);
	}

	@DisplayName("금액이 바뀌었다는 거부를 받은 뒤 바뀐 금액으로 다시 보내면 주문이 만들어진다")
	@Test
	void createOrder_whenResentWithChangedAmount_creates() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		changeProduct(apple, product -> product.update(
			product.getName(), APPLE_PRICE + 500, null, null, ProductStatus.ON_SALE));
		rejected(memberId, "viewed", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_AMOUNT_CHANGED");

		JsonNode data = created(memberId, "reviewed", body(APPLE_PRICE + 500, "DIRECT", item(apple, 1)));

		assertThat(data.get("totalPrice").asLong()).isEqualTo(APPLE_PRICE + 500);
	}

	@DisplayName("여러 상품의 가격이 함께 바뀌었어도 합계가 본 금액과 같으면 주문이 만들어진다")
	@Test
	void createOrder_whenPricesChangedButTotalSame_creates() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		changeProduct(apple, product -> product.update(
			product.getName(), APPLE_PRICE + 1_000, null, null, ProductStatus.ON_SALE));
		changeProduct(pear, product -> product.update(
			product.getName(), PEAR_PRICE - 1_000, null, null, ProductStatus.ON_SALE));

		JsonNode data = created(memberId, "same-total", body(APPLE_PRICE + PEAR_PRICE, "DIRECT", item(apple, 1), item(pear, 1)));

		assertThat(data.get("totalPrice").asLong()).isEqualTo(APPLE_PRICE + PEAR_PRICE);
	}

	@DisplayName("int 상한을 넘는 본 금액은 합계가 넘치지 않으면 금액이 바뀌었다는 거부다")
	@Test
	void createOrder_whenExpectedAmountBeyondIntButTotalFits_rejectsAsAmountChanged() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);

		rejected(memberId, "big-expected", body(3_000_000_000L, "DIRECT", item(apple, 1)), 409, "ORDER_AMOUNT_CHANGED");

		assertThat(stockOf(apple)).isEqualTo(STOCK);
	}

	@DisplayName("로그인하지 않은 주문 생성은 로그인 필요 응답이고 재고가 그대로다")
	@Test
	void createOrder_whenNotLoggedIn_answersUnauthorizedWithoutChange() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);

		JsonNode response = perform(post("/orders")
			.header("Idempotency-Key", "anonymous")
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(APPLE_PRICE, "DIRECT", item(apple, 1))), 401);

		assertThat(response.get("code").asText()).isEqualTo("UNAUTHORIZED");
		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertThat(orderPersistence.count()).isZero();
		assertNothingInProgress(memberId);
	}

	@DisplayName("입력 제약을 어긴 주문 생성은 INVALID_REQUEST이고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("inputConstraintViolations")
	void createOrder_whenInputConstraintBroken_answersInvalidRequestWithoutChange(
		String description, String idempotencyKey, BodyTemplate template) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);

		MockHttpServletRequestBuilder request = post("/orders")
			.header("Authorization", token(memberId))
			.contentType(MediaType.APPLICATION_JSON)
			.content(template.render(apple, pear));
		if (idempotencyKey != null) {
			request.header("Idempotency-Key", idempotencyKey);
		}
		JsonNode response = perform(request, 400);

		assertThat(response.get("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(stockOf(apple)).isEqualTo(STOCK);
		assertThat(stockOf(pear)).isEqualTo(STOCK);
		assertNothingInProgress(memberId);
	}

	static Stream<Arguments> inputConstraintViolations() {
		BodyTemplate valid = (apple, pear) -> body(APPLE_PRICE, "DIRECT", item(apple, 1));
		return Stream.of(
			Arguments.of("Idempotency-Key 없음", null, valid),
			Arguments.of("Idempotency-Key 빈 값", "", valid),
			Arguments.of("Idempotency-Key 65자", "k".repeat(65), valid),
			Arguments.of("상품 목록 없음", "input",
				(BodyTemplate)(apple, pear) -> "{\"expectedAmount\": 10000, \"orderSource\": \"DIRECT\"}"),
			Arguments.of("상품 목록 빈 배열", "input", (BodyTemplate)(apple, pear) -> body(APPLE_PRICE, "DIRECT")),
			Arguments.of("같은 상품 두 줄", "input",
				(BodyTemplate)(apple, pear) -> body(APPLE_PRICE * 3, "DIRECT", item(apple, 1), item(apple, 2))),
			Arguments.of("상품 번호 0", "input", (BodyTemplate)(apple, pear) -> body(APPLE_PRICE, "DIRECT", item(0L, 1))),
			Arguments.of("상품 번호가 정수가 아님", "input", (BodyTemplate)(apple, pear) ->
				"{\"items\": [{\"productId\": 1.5, \"quantity\": 1}], \"expectedAmount\": 10000, \"orderSource\": \"DIRECT\"}"),
			Arguments.of("수량 0", "input", (BodyTemplate)(apple, pear) -> body(APPLE_PRICE, "DIRECT", item(apple, 0))),
			Arguments.of("수량 100", "input",
				(BodyTemplate)(apple, pear) -> body(APPLE_PRICE * 100, "DIRECT", item(apple, 100))),
			Arguments.of("수량 없음", "input", (BodyTemplate)(apple, pear) ->
				"{\"items\": [{\"productId\": " + apple + "}], \"expectedAmount\": 10000, \"orderSource\": \"DIRECT\"}"),
			Arguments.of("본 금액 없음", "input", (BodyTemplate)(apple, pear) ->
				"{\"items\": [" + item(apple, 1) + "], \"orderSource\": \"DIRECT\"}"),
			Arguments.of("본 금액 0", "input", (BodyTemplate)(apple, pear) -> body(0, "DIRECT", item(apple, 1))),
			Arguments.of("주문 경로 없음", "input", (BodyTemplate)(apple, pear) ->
				"{\"items\": [" + item(apple, 1) + "], \"expectedAmount\": 10000}"),
			Arguments.of("주문 경로 모르는 값", "input", (BodyTemplate)(apple, pear) -> body(APPLE_PRICE, "SHOP", item(apple, 1)))
		);
	}

	// ── 주문 뒤 바뀐 상품과 가격 ─────────────────────────────────────────────

	@DisplayName("주문 뒤 상품이 판매 중지·품절·삭제돼도 만료 시점 전이면 결제를 완료할 수 있다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("changesAfterOrdering")
	void pay_whenProductChangedAfterOrdering_completes(String description, Consumer<Product> change) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String body = body(APPLE_PRICE, "DIRECT", item(apple, 1));
		long orderId = created(memberId, "changed-after", body).get("orderId").asLong();
		changeProduct(apple, change);

		JsonNode approved = pay(memberId, orderId);

		assertThat(approved.get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(created(memberId, "changed-after", body).get("status").asText()).isEqualTo("PAID");
	}

	static Stream<Arguments> changesAfterOrdering() {
		return Stream.of(
			Arguments.of("판매 중지", (Consumer<Product>)product -> product.update(
				product.getName(), APPLE_PRICE, null, null, ProductStatus.STOPPED)),
			Arguments.of("품절", (Consumer<Product>)product -> product.update(
				product.getName(), APPLE_PRICE, null, null, ProductStatus.SOLD_OUT)),
			Arguments.of("삭제", (Consumer<Product>)Product::softDelete)
		);
	}

	@DisplayName("주문 뒤 가격이 바뀌어도 결제 금액은 처음 주문 금액이고 일부 취소의 환불 금액은 주문 때 단가로 계산된다")
	@Test
	void payAndCancel_whenPriceChangedAfterOrdering_useOrderAmountAndUnitPrice() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		long orderId = created(memberId, "price-fixed",
			body(APPLE_PRICE * 2 + PEAR_PRICE, "DIRECT", item(apple, 2), item(pear, 1))).get("orderId").asLong();
		changeProduct(apple, product -> product.update(
			product.getName(), APPLE_PRICE * 3, null, null, ProductStatus.ON_SALE));

		JsonNode started = startPayment(memberId, orderId);
		approve(memberId, started.get("paymentNumber").asText(), started.get("amount").asLong());
		Long appleItemId = orderPersistence.findItemIds(orderId).getFirst();
		JsonNode canceled = cancel(memberId, orderId,
			"{\"items\": [{\"orderItemId\": " + appleItemId + ", \"quantity\": 1}]}");

		assertThat(started.get("amount").asInt()).isEqualTo(APPLE_PRICE * 2 + PEAR_PRICE);
		assertThat(canceled.get("refundedAmount").asInt()).isEqualTo(APPLE_PRICE);
	}

	// ── int 상한을 넘는 주문 ─────────────────────────────────────────────

	@DisplayName("1,000만 원짜리 상품 세 종류를 99개씩 주문하면 int 상한을 넘는 합계로 주문이 만들어지고 저장값·진행 중인 주문·결제 시작 금액이 그 합계다")
	@Test
	void createOrder_whenTotalExceedsInt_createsWithFullAmount() throws Exception {
		Long memberId = member();
		List<Long> products = largeProducts();

		JsonNode data = created(memberId, "large", largeBody(products, LARGE_TOTAL));
		long orderId = data.get("orderId").asLong();

		assertThat(data.get("totalPrice").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(data.get("status").asText()).isEqualTo("INIT");
		assertThat(orderPersistence.findById(orderId).orElseThrow().getTotalPrice()).isEqualTo(LARGE_TOTAL);
		assertThat(inProgressOrder(memberId).get("totalPrice").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(startPayment(memberId, orderId).get("amount").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(stockOf(products.get(0))).isEqualTo(STOCK - 99);
	}

	@DisplayName("가격이 2,200만 원인 상품 99개를 주문하면 주문 금액·결제 시작 금액·그 품목을 모두 취소한 환불 금액이 2,178,000,000이다")
	@Test
	void payAndCancel_whenSingleLineExceedsInt_keepsFullAmount() throws Exception {
		Long memberId = member();
		Long product = product(22_000_000, STOCK);
		long orderId = created(memberId, "large-line", body(2_178_000_000L, "DIRECT", item(product, 99)))
			.get("orderId").asLong();

		JsonNode started = startPayment(memberId, orderId);
		approve(memberId, started.get("paymentNumber").asText(), started.get("amount").asLong());
		JsonNode canceled = cancel(memberId, orderId,
			"{\"items\": [{\"orderItemId\": " + orderPersistence.findItemIds(orderId).getFirst() + ", \"quantity\": 99}]}");

		assertThat(started.get("amount").asLong()).isEqualTo(2_178_000_000L);
		assertThat(canceled.get("refundedAmount").asLong()).isEqualTo(2_178_000_000L);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::amount).containsExactly(2_178_000_000L);
	}

	@DisplayName("int 상한을 넘는 주문 뒤 가격을 내려도 결제 금액은 주문 금액이고, 세 품목을 함께 취소하면 주문 때 단가로 계산한 그 금액 그대로 결제사 취소를 보내 환불한다")
	@Test
	void payAndCancel_whenTotalExceedsInt_usesFullAmountThroughRefund() throws Exception {
		Long memberId = member();
		List<Long> products = largeProducts();
		long orderId = created(memberId, "large-pay", largeBody(products, LARGE_TOTAL)).get("orderId").asLong();
		changeProduct(products.get(0), product -> product.update(product.getName(), 1_000, null, null,
			ProductStatus.ON_SALE));

		JsonNode started = startPayment(memberId, orderId);
		String paymentNumber = started.get("paymentNumber").asText();
		JsonNode approved = approve(memberId, paymentNumber, started.get("amount").asLong());
		Payment paid = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow();
		List<Long> itemIds = orderPersistence.findItemIds(orderId);
		JsonNode canceled = cancel(memberId, orderId, "{\"items\": ["
			+ "{\"orderItemId\": " + itemIds.get(0) + ", \"quantity\": 99}, "
			+ "{\"orderItemId\": " + itemIds.get(1) + ", \"quantity\": 99}, "
			+ "{\"orderItemId\": " + itemIds.get(2) + ", \"quantity\": 99}]}");

		assertThat(started.get("amount").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(approved.get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(paid.getAmount()).isEqualTo(LARGE_TOTAL);
		assertThat(paid.getApprovedAmount()).isEqualTo(LARGE_TOTAL);
		assertThat(canceled.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(canceled.get("refundedAmount").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(canceled.get("remainingAmount").asLong()).isZero();
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::amount).containsExactly(LARGE_TOTAL);
		assertThat(refundPersistence.findAll()).extracting(Refund::getAmount, Refund::getStatus)
			.containsExactly(tuple(LARGE_TOTAL, RefundStatus.SUCCEEDED));
		Payment refunded = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow();
		assertThat(refunded.getRefundOpenedAmount()).isEqualTo(LARGE_TOTAL);
		assertThat(refunded.getRefundSucceededAmount()).isEqualTo(LARGE_TOTAL);
	}

	@DisplayName("int 상한을 넘는 주문의 결제창 금액이 주문 금액보다 정확히 2의 32제곱 크면 결제사를 부르지 않고 결제 실패다")
	@Test
	void approve_whenWindowAmountDiffersFromLargeOrderByTwoToThe32_failsWithoutCallingGateway() throws Exception {
		Long memberId = member();
		long orderId = created(memberId, "large-window", largeBody(largeProducts(), LARGE_TOTAL))
			.get("orderId").asLong();
		String paymentNumber = startPayment(memberId, orderId).get("paymentNumber").asText();

		JsonNode answered = approve(memberId, paymentNumber, LARGE_TOTAL + TWO_TO_32);

		assertThat(answered.get("status").asText()).isEqualTo("FAILED");
		assertThat(paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow().getCloseCode())
			.isEqualTo(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH);
		assertThat(pg.approveCalls()).isZero();
	}

	@DisplayName("결제사가 int 상한을 넘는 주문 금액보다 정확히 2의 32제곱 큰 금액으로 승인했다고 답하면 받아들이지 않고 승인한 금액 그대로 환불을 연다")
	@Test
	void approve_whenApprovedAmountDiffersFromLargeOrderByTwoToThe32_rejectsAndRefundsApprovedAmount() throws Exception {
		Long memberId = member();
		long orderId = created(memberId, "large-mismatch", largeBody(largeProducts(), LARGE_TOTAL))
			.get("orderId").asLong();
		String paymentNumber = startPayment(memberId, orderId).get("paymentNumber").asText();
		pg.answerApproval((payment, amount) -> FakePaymentGateway.approved(
			payment.getPaymentNumber(), payment.getPgPaymentKey(), amount + TWO_TO_32, PgMethod.CARD));

		JsonNode answered = approve(memberId, paymentNumber, LARGE_TOTAL);

		Payment rejected = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow();
		assertThat(answered.get("status").asText()).isEqualTo("REJECTED");
		assertThat(answered.get("refundAmount").asLong()).isEqualTo(LARGE_TOTAL + TWO_TO_32);
		assertThat(rejected.getCloseCode()).isEqualTo(PaymentCloseCode.AMOUNT_MISMATCH);
		assertThat(rejected.getApprovedAmount()).isEqualTo(LARGE_TOTAL + TWO_TO_32);
		assertThat(refundPersistence.findAll()).extracting(Refund::getAmount).containsExactly(LARGE_TOTAL + TWO_TO_32);
	}

	// ── 진행 중인 주문 ─────────────────────────────────────────────

	@DisplayName("진행 중인 주문이 있으면 새 키로 같은 상품이나 다른 상품을 되풀이해 보내도 진행 중인 주문 거부이고 앞 주문과 재고가 그대로다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"같은 상품", "다른 상품"})
	void createOrder_whenInProgressOrderExists_rejectsNewKeyWithoutChange(String description) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, STOCK);
		String firstBody = body(APPLE_PRICE, "DIRECT", item(apple, 1));
		long firstOrderId = created(memberId, "first", firstBody).get("orderId").asLong();
		String nextBody = description.equals("같은 상품")
			? body(APPLE_PRICE * 2, "CART", item(apple, 2))
			: body(PEAR_PRICE, "DIRECT", item(pear, 1));

		rejected(memberId, "next", nextBody, 409, "ORDER_IN_PROGRESS");
		rejected(memberId, "next", nextBody, 409, "ORDER_IN_PROGRESS");
		rejected(memberId, "another", nextBody, 409, "ORDER_IN_PROGRESS");

		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
		assertThat(stockOf(pear)).isEqualTo(STOCK);
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertInProgress(memberId, firstOrderId);
		JsonNode first = created(memberId, "first", firstBody);
		assertThat(first.get("orderId").asLong()).isEqualTo(firstOrderId);
		assertThat(first.get("status").asText()).isEqualTo("INIT");
	}

	@DisplayName("확인 중인 결제가 있는 주문은 만료 시점이 지나도 진행 중이라 새 키의 주문 생성이 거부되고 앞 주문과 결제가 그대로다")
	@Test
	void createOrder_whenPendingPaymentPastDeadline_rejectsAsInProgress() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		long firstOrderId = created(memberId, "first", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		Payment pending = markApprovalCalled(startedPayment(memberId, firstOrderId));
		movePastDeadline(firstOrderId);

		rejected(memberId, "next", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_IN_PROGRESS");

		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
		assertThat(orderPersistence.getOrderStatusById(firstOrderId)).isEqualTo(OrderStatus.INIT);
		assertInProgress(memberId, firstOrderId);
		assertThat(inProgressOrder(memberId).get("pendingPaymentNumber").asText()).isEqualTo(pending.getPaymentNumber());
		assertThat(paymentPersistence.findById(pending.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(outboxPersistence.count()).isZero();
	}

	@DisplayName("만료 시점이 지났고 확인 중인 결제가 없는 옛 주문은 새 주문을 막지 않고, 같은 트랜잭션에서 주문 만료로 취소되며 재고는 한 번만 돌아온다")
	@Test
	void createOrder_whenPreviousOrderPastDeadline_expiresItAndCreatesNewOrder() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		String previousBody = body(APPLE_PRICE * 2, "DIRECT", item(apple, 2));
		long previousOrderId = created(memberId, "previous", previousBody).get("orderId").asLong();
		Payment ready = startedPayment(memberId, previousOrderId);
		movePastDeadline(previousOrderId);

		JsonNode next = created(memberId, "next", body(APPLE_PRICE, "DIRECT", item(apple, 1)));

		long nextOrderId = next.get("orderId").asLong();
		assertThat(nextOrderId).isNotEqualTo(previousOrderId);
		assertThat(next.get("status").asText()).isEqualTo("INIT");
		assertInProgress(memberId, nextOrderId);
		assertThat(created(memberId, "previous", previousBody).get("status").asText()).isEqualTo("CANCELED");
		Payment closed = paymentPersistence.findById(ready.getId()).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		rejected(memberId, "after", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_IN_PROGRESS");

		// 옛 주문의 재고는 만료 배치처럼 재고 복구 이벤트로 돌아온다. 그 처리를 다시 불러도 더 늘지 않는다.
		assertThat(outboxPersistence.count()).isEqualTo(1);
		assertThat(stockOf(apple)).isEqualTo(STOCK - 3);
		restoreStock();
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
		restoreStock();
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("옛 주문을 만료한 주문 생성이 거부되면 그 만료도 함께 롤백되어 옛 주문과 결제가 그대로다")
	@Test
	void createOrder_whenRejectedAfterExpiringPreviousOrder_rollsBackExpiry() throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		Long pear = product(PEAR_PRICE, 0);
		long previousOrderId = created(memberId, "previous", body(APPLE_PRICE, "DIRECT", item(apple, 1)))
			.get("orderId").asLong();
		Payment ready = startedPayment(memberId, previousOrderId);
		movePastDeadline(previousOrderId);

		rejected(memberId, "next", body(PEAR_PRICE, "DIRECT", item(pear, 1)), 409, "ORDER_OUT_OF_STOCK");

		assertThat(orderPersistence.getOrderStatusById(previousOrderId)).isEqualTo(OrderStatus.INIT);
		// 옛 주문은 만료 시점이 지나 진행 중이 아니지만 자리는 그대로 쥐고 있다.
		assertThat(orderPersistence.findInProgressOrderId(memberId)).contains(previousOrderId);
		assertThat(inProgressOrder(memberId).isNull()).isTrue();
		assertThat(paymentPersistence.findById(ready.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(outboxPersistence.count()).isZero();
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("주문 생성이 재고 차감에서 거부되거나 오류로 끝나면 진행 중인 주문이 남지 않아 이어서 보낸 새 주문이 만들어진다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"재고 부족", "오류"})
	void createOrder_whenDecreaseFails_leavesNothingInProgress(String description) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		RuntimeException failure = description.equals("재고 부족")
			? new StockException(StockErrorCode.OUT_OF_STOCK)
			: new IllegalStateException("재고 차감 중 오류");
		willThrow(failure).given(decreaseStockService).decrease(eq(apple), anyInt());

		if (description.equals("재고 부족")) {
			rejected(memberId, "failed", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_OUT_OF_STOCK");
		} else {
			rejected(memberId, "failed", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 500, "INTERNAL_ERROR");
		}

		assertNothingInProgress(memberId);
		assertThat(orderPersistence.count()).isZero();
		reset(decreaseStockService);
		JsonNode next = created(memberId, "next", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		assertThat(next.get("status").asText()).isEqualTo("INIT");
		assertThat(stockOf(apple)).isEqualTo(STOCK - 1);
	}

	@DisplayName("앞 주문이 결제 완료되거나, 결제 뒤 모두 취소되거나, 주문 만료로 취소되면 새 키로 보낸 주문이 만들어지고 재고가 준다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"결제 완료", "결제 뒤 모두 취소", "주문 만료"})
	void createOrder_whenPreviousOrderLeftBeforePayment_createsNewOrder(String description) throws Exception {
		Long memberId = member();
		Long apple = product(APPLE_PRICE, STOCK);
		long previousOrderId = created(memberId, "previous", body(APPLE_PRICE, "DIRECT", item(apple, 1)))
			.get("orderId").asLong();
		switch (description) {
			case "결제 완료" -> pay(memberId, previousOrderId);
			case "결제 뒤 모두 취소" -> {
				pay(memberId, previousOrderId);
				cancel(memberId, previousOrderId, null);
			}
			default -> {
				movePastDeadline(previousOrderId);
				assertThat(expireOrderService.expireOrder(previousOrderId, LocalDateTime.now())).isTrue();
			}
		}
		assertNothingInProgress(memberId);
		int stockBefore = stockOf(apple);

		JsonNode next = created(memberId, "next", body(APPLE_PRICE * 2, "DIRECT", item(apple, 2)));

		assertThat(next.get("orderId").asLong()).isNotEqualTo(previousOrderId);
		assertThat(next.get("status").asText()).isEqualTo("INIT");
		assertThat(stockOf(apple)).isEqualTo(stockBefore - 2);
		assertInProgress(memberId, next.get("orderId").asLong());
	}

	@DisplayName("마지막 재고로 만든 주문이 주문 만료로 취소돼 재고가 돌아오면 새 주문이 만들어지고, 재고가 0일 때와 돌아온 뒤 판매 상태가 주문 전과 같다")
	@Test
	void createOrder_whenLastStockOrderExpiredAndRestored_createsNewOrder() throws Exception {
		Long buyer = member();
		Long nextBuyer = member();
		Long apple = product(APPLE_PRICE, 1);
		long orderId = created(buyer, "last", body(APPLE_PRICE, "DIRECT", item(apple, 1))).get("orderId").asLong();
		assertThat(stockOf(apple)).isZero();
		assertThat(productStatusOf(apple)).isEqualTo(ProductStatus.ON_SALE);
		rejected(nextBuyer, "too-early", body(APPLE_PRICE, "DIRECT", item(apple, 1)), 409, "ORDER_OUT_OF_STOCK");

		movePastDeadline(orderId);
		expireOrderService.expireOrder(orderId, LocalDateTime.now());
		restoreStock();

		assertThat(stockOf(apple)).isEqualTo(1);
		assertThat(productStatusOf(apple)).isEqualTo(ProductStatus.ON_SALE);
		JsonNode next = created(nextBuyer, "after-restore", body(APPLE_PRICE, "DIRECT", item(apple, 1)));
		assertThat(next.get("status").asText()).isEqualTo("INIT");
		assertThat(stockOf(apple)).isZero();
	}

	// ── 헬퍼 ──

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

	/** 쌓인 재고 복구 이벤트를 모두 소비한다. relay와 메시지 소비를 거치지 않고 소비 처리를 직접 부른다 */
	private void restoreStock() throws Exception {
		for (OutboxEvent event : outboxPersistence.findAll()) {
			JsonNode payload = objectMapper.readTree(event.getPayload());
			List<StockRestoreConsumeCommand.Item> items = new ArrayList<>();
			for (JsonNode item : payload.get("items")) {
				items.add(StockRestoreConsumeCommand.Item.builder()
					.productId(item.get("productId").asLong())
					.quantity(item.get("quantity").asInt())
					.build());
			}
			stockRestoreOutboxConsumeService.consume(
				StockRestoreConsumeCommand.builder().eventId(event.getEventId()).items(items).build());
		}
	}

	/** 운영자가 상품 상세에서 보는 판매 상태 */
	private ProductStatus productStatusOf(Long productId) {
		return productPersistence.findById(productId).orElseThrow().getStatus();
	}

	@FunctionalInterface
	interface BodyTemplate {
		String render(Long apple, Long pear);
	}

	private static String body(long expectedAmount, String orderSource, String... items) {
		return "{\"items\": [" + String.join(", ", items) + "], \"expectedAmount\": " + expectedAmount
			+ ", \"orderSource\": \"" + orderSource + "\"}";
	}

	/** 1,000만 원짜리 상품 세 종류 */
	private List<Long> largeProducts() {
		return List.of(product(10_000_000, STOCK), product(10_000_000, STOCK), product(10_000_000, STOCK));
	}

	/** 상품마다 99개씩 담은 바로 주문 */
	private static String largeBody(List<Long> products, long expectedAmount) {
		return body(expectedAmount, "DIRECT",
			item(products.get(0), 99), item(products.get(1), 99), item(products.get(2), 99));
	}

	private static String item(Long productId, int quantity) {
		return "{\"productId\": " + productId + ", \"quantity\": " + quantity + "}";
	}

	private JsonNode created(Long memberId, String idempotencyKey, String body) throws Exception {
		JsonNode response = perform(createRequest(memberId, idempotencyKey, body), 201);
		assertThat(response.get("code").asText()).isEqualTo("SUCCESS");
		return response.get("data");
	}

	private void rejected(Long memberId, String idempotencyKey, String body, int httpStatus, String code)
		throws Exception {
		JsonNode response = perform(createRequest(memberId, idempotencyKey, body), httpStatus);
		assertThat(response.get("code").asText()).isEqualTo(code);
	}

	private MockHttpServletRequestBuilder createRequest(Long memberId, String idempotencyKey, String body) {
		return post("/orders")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
	}

	private JsonNode startPayment(Long memberId, long orderId) throws Exception {
		return perform(post("/payments")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "pay-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}"), 200).get("data");
	}

	private JsonNode approve(Long memberId, String paymentNumber, long amount) throws Exception {
		return perform(post("/payments/" + paymentNumber + "/approve")
			.header("Authorization", token(memberId))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"pk-" + paymentNumber + "\", \"amount\": " + amount + "}"), 200).get("data");
	}

	private JsonNode pay(Long memberId, long orderId) throws Exception {
		JsonNode started = startPayment(memberId, orderId);
		return approve(memberId, started.get("paymentNumber").asText(), started.get("amount").asLong());
	}

	private JsonNode cancel(Long memberId, long orderId, String body) throws Exception {
		MockHttpServletRequestBuilder request = post("/orders/" + orderId + "/cancel")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "cancel-" + UUID.randomUUID());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return perform(request, 200).get("data");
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

	/** 상품 조회에 보이지 않을 수 있는 상품의 재고. 재고 테이블을 읽는다 */
	private int storedStockOf(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	private void assertNothingInProgress(Long memberId) throws Exception {
		assertThat(orderPersistence.findInProgressOrderId(memberId)).isEmpty();
		assertThat(inProgressOrder(memberId).isNull()).isTrue();
	}

	private void assertInProgress(Long memberId, long orderId) throws Exception {
		assertThat(orderPersistence.findInProgressOrderId(memberId)).contains(orderId);
		assertThat(inProgressOrder(memberId).get("orderId").asLong()).isEqualTo(orderId);
	}

	/** 진행 중인 주문 조회 응답의 {@code order}. 없으면 JSON null 노드다 */
	private JsonNode inProgressOrder(Long memberId) throws Exception {
		JsonNode data = perform(get("/orders/in-progress").header("Authorization", token(memberId)), 200).get("data");
		assertThat(data.has("order")).isTrue();
		return data.get("order");
	}

	private static String token(Long memberId) {
		return "Bearer " + TOKEN_PREFIX + memberId;
	}

	private Long member() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("create-api-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u-" + suffix.substring(0, 5)))).getId();
	}

	private Long product(int price, int stock) {
		Long productId = productWithoutStock(price);
		stockPersistence.save(Stock.create(productId, stock));
		return productId;
	}

	private Long productWithoutStock(int price) {
		return productPersistence.save(Product.create("상품-" + UUID.randomUUID().toString().substring(0, 6),
			price, null, null, ProductStatus.ON_SALE)).getId();
	}

	/** 상품을 바꿔 커밋한다. 판매 상태·가격·삭제를 바꾸는 운영자 변경을 대신한다 */
	private Long changeProduct(Long productId, Consumer<Product> change) {
		Product product = productPersistence.findById(productId).orElseThrow();
		change.accept(product);
		productPersistence.save(product);
		return productId;
	}
}
