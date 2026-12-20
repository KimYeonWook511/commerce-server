package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.cartOrder;
import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.approved;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.undetermined;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.cart.presentation.http.request.CartItemAddRequest;
import com.commerce.cart.presentation.http.request.CartItemUpdateRequest;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.application.usecase.AbandonOrderUseCase;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.CartItemSubtractor;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.VisibleState;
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

/**
 * 장바구니 주문의 결제가 완료되면 구매자의 장바구니에서 주문 수량만큼 빠지는지를 실제 DB에서 본다. 결제사는 테스트가
 * 답을 정하는 가짜다.
 *
 * <p>빼기는 결제 완료를 확정하는 트랜잭션 안에서 일어나, 결제 완료가 보이는 때 기다리지 않고 장바구니를 읽는다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	CartPersistenceTestSupport.class
})
class PaymentCompleteCartRemovalIntegrationTest {

	private static final int APPLE_PRICE = 1_000;
	private static final int PEAR_PRICE = 2_000;
	private static final int STOCK = 50;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private PaymentApprovalService paymentApprovalService;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private AbandonOrderUseCase abandonOrderUseCase;

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemUseCase removeCartItemUseCase;

	@MockitoSpyBean
	private CartItemSubtractor cartItemSubtractor;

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

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	private FakePaymentGateway gateway;

	/** 멈춰 둔 시각. 비어 있으면 실제 시각이 흐른다 */
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
		now.set(null);
		willAnswer(invocation -> {
			LocalDateTime fixed = now.get();
			return fixed == null ? Instant.now() : fixed.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, cartPersistence,
			memberPersistence, productPersistence, stockPersistence, orderPersistence
		);
	}

	// ── 빠지는 것 ────────────────────────────────────────────────

	@DisplayName("장바구니 주문의 결제가 완료되면 주문한 상품이 담긴 수량에서 주문 수량만큼 빠지고, 주문 수량 이상 담겼던 상품은 없어지며 주문하지 않은 상품과 다른 회원의 장바구니는 그대로다")
	@Test
	void approve_whenCartOrderCompletes_subtractsOnlyOrderedProductsOfBuyer() {
		Long buyer = saveMember();
		Long other = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		Long pear = saveProduct(PEAR_PRICE);
		Long kiwi = saveProduct(APPLE_PRICE);
		Long grape = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		putInCart(buyer, pear, 2);
		putInCart(buyer, kiwi, 2);
		putInCart(buyer, grape, 3);
		putInCart(other, apple, 5);
		Attempt attempt = startCart(buyer,
			line(apple, 2, APPLE_PRICE), line(pear, 2, PEAR_PRICE), line(kiwi, 3, APPLE_PRICE));

		PaymentView result = approve(attempt);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3), entry(grape, 3));
		assertThat(cartOf(other)).containsOnly(entry(apple, 5));
	}

	@DisplayName("장바구니에 담긴 상품을 바로 주문해 결제가 완료되면 장바구니가 수량까지 그대로다")
	@Test
	void approve_whenDirectOrderCompletes_leavesCartUnchanged() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		Long pear = saveProduct(PEAR_PRICE);
		putInCart(buyer, apple, 5);
		putInCart(buyer, pear, 2);
		Attempt attempt = startDirect(buyer, line(apple, 2, APPLE_PRICE), line(pear, 2, PEAR_PRICE));

		PaymentView result = approve(attempt);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5), entry(pear, 2));
	}

	@DisplayName("같은 장바구니에서 같은 상품을 같은 수량으로 주문해도 장바구니에서 빠지는지는 주문 경로로만 갈린다")
	@Test
	void approve_whenSameOrderDiffersOnlyBySource_removesOnlyForCartSource() {
		Long cartBuyer = saveMember();
		Long directBuyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(cartBuyer, apple, 4);
		putInCart(directBuyer, apple, 4);

		approve(startCart(cartBuyer, line(apple, 1, APPLE_PRICE)));
		approve(startDirect(directBuyer, line(apple, 1, APPLE_PRICE)));

		assertThat(cartOf(cartBuyer)).containsOnly(entry(apple, 3));
		assertThat(cartOf(directBuyer)).containsOnly(entry(apple, 4));
	}

	@DisplayName("빠지는 때 장바구니에 없는 상품은 건너뛰어 장바구니가 그대로이고 결제는 완료다")
	@Test
	void approve_whenOrderedProductNotInCart_leavesCartAndCompletes() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		Long pear = saveProduct(PEAR_PRICE);
		Long grape = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 1);
		putInCart(buyer, grape, 2);
		Attempt attempt = startCart(buyer, line(apple, 1, APPLE_PRICE), line(pear, 1, PEAR_PRICE));
		removeCartItemUseCase.remove(buyer, apple);

		PaymentView result = approve(attempt);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.PAID);
		assertThat(cartOf(buyer)).containsOnly(entry(grape, 2));
	}

	@DisplayName("결제하는 동안 더 담거나 수량을 바꿨으면 빠지는 때의 수량에서 주문 수량을 뺀다")
	@Test
	void approve_whenCartChangedDuringPayment_subtractsFromQuantityAtRemoval() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		Long pear = saveProduct(PEAR_PRICE);
		putInCart(buyer, apple, 2);
		putInCart(buyer, pear, 2);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE), line(pear, 1, PEAR_PRICE));
		addCartItemUseCase.add(buyer, addRequest(apple, 3));
		updateCartItemQuantityUseCase.update(buyer, pear, updateRequest(4));

		approve(attempt);

		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3), entry(pear, 3));
	}

	@DisplayName("같은 상품의 두 장바구니 주문이 잇달아 결제 완료되면 두 주문 수량의 합만큼 빠진다")
	@Test
	void approve_whenTwoCartOrdersCompleteInTurn_subtractsSumOfQuantities() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);

		approve(startCart(buyer, line(apple, 2, APPLE_PRICE)));
		approve(startCart(buyer, line(apple, 1, APPLE_PRICE)));

		assertThat(cartOf(buyer)).containsOnly(entry(apple, 2));
	}

	// ── 한 번만 빠지는 것 ────────────────────────────────────────

	@DisplayName("완료된 시도에 승인 요청과 결제 상태 조회를 여러 번 보내도 장바구니에서 한 번만 빠진다")
	@Test
	void approve_whenCompletedAttemptRequestedAgain_subtractsOnce() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		approve(attempt);

		approve(attempt);
		approve(attempt);
		get(attempt);
		get(attempt);

		assertThat(get(attempt).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));
	}

	@DisplayName("확인 중이던 시도는 빠지지 않다가 대사가 완료로 확정할 때 한 번 빠지고, 그 뒤 대사와 승인 요청이 다시 와도 그대로다")
	@Test
	void reconcile_whenPendingAttemptConfirmed_subtractsOnce() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		gateway.answerApproval(undetermined(false, false, null));

		assertThat(approve(attempt).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));

		answerLookupApproved(attempt);
		reconcileAfterOneMinute();
		reconcileAfterOneMinute();
		approve(attempt);

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));
	}

	@DisplayName("완료된 시도의 같은 승인을 결제 완료 확정에 다시 불러도, 다른 시도의 답으로 다시 드러나도 장바구니에서 다시 빠지지 않는다")
	@Test
	void confirm_whenSameApprovalRevealedAgain_doesNotSubtractAgain() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		approve(attempt);
		Payment completed = reload(attempt);
		PgApproval sameApproval = PgApproval.of(completed.getPaymentNumber(), completed.getPgPaymentKey(),
			completed.getAmount(), PgMethod.CARD, "tx-" + completed.getPaymentNumber());
		Attempt revealer = startDirect(saveMember(), line(saveProduct(APPLE_PRICE), 1, APPLE_PRICE));
		Long revealerId = reload(revealer).getId();
		paymentService.markInProgress(revealerId, "pg-key-" + (++uniqueSuffix), LocalDateTime.now());

		paymentApprovalService.complete(completed.getId(), attempt.orderId(), sameApproval);
		paymentApprovalService.completeOtherAndFail(completed.getId(), attempt.orderId(), revealerId, sameApproval);

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(reload(revealer).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));
	}

	@DisplayName("결제사가 승인한 장바구니 주문의 결제 완료 확정이 장바구니 빼기의 DB 오류로 커밋되지 않으면 시도는 확인 중이고, 대사가 완료로 확정하면서 한 번 빠진다")
	@Test
	void approve_whenSubtractionFailsOnDbError_leavesPendingThenReconcileSubtractsOnce() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		willThrow(new DataAccessResourceFailureException("장바구니 빼기 실패"))
			.willCallRealMethod()
			.given(cartItemSubtractor).subtract(any(), any());

		PaymentView result = approve(attempt);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.approvedPaymentNumbers()).containsExactly(attempt.paymentNumber());
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.INIT);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));

		answerLookupApproved(attempt);
		reconcileAfterOneMinute();

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.PAID);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));
		then(cartItemSubtractor).should(times(2)).subtract(any(), any());
	}

	// ── 빠지지 않는 것 ────────────────────────────────────────────

	@DisplayName("장바구니 주문의 승인이 거절되면 장바구니가 그대로다")
	@Test
	void approve_whenDeclined_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		gateway.answerApproval(declined("한도 초과"));

		assertThat(approve(attempt).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("장바구니 주문의 승인을 받아들이지 않으면 장바구니가 그대로다")
	@Test
	void approve_whenRejected_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));

		assertThat(approve(attempt).status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("장바구니 주문의 승인 결과를 확인 중이면 장바구니가 그대로다")
	@Test
	void approve_whenPending_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		gateway.answerApproval(undetermined(false, false, null));

		assertThat(approve(attempt).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("새 결제 시작으로 중단된 장바구니 주문의 시도는 장바구니를 바꾸지 않는다")
	@Test
	void start_whenAttemptAbortedByNewStart_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt first = startCart(buyer, line(apple, 2, APPLE_PRICE));

		start(buyer, first.orderId());

		assertThat(get(first).status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("장바구니 주문이 주문 만료로 취소되면 장바구니가 그대로다")
	@Test
	void expireOrder_whenCartOrderExpires_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));
		orderPersistence.moveCreatedAt(attempt.orderId(), LocalDateTime.now().minusDays(1));

		boolean expired = expireOrderService.expireOrder(attempt.orderId(), LocalDateTime.now());

		assertThat(expired).isTrue();
		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("장바구니 주문을 기존 주문 포기로 취소하면 장바구니가 그대로다")
	@Test
	void abandon_whenCartOrderAbandoned_leavesCart() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		putInCart(buyer, apple, 5);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE));

		abandonOrderUseCase.abandon(buyer, attempt.orderId());

		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 5));
	}

	@DisplayName("결제가 완료된 장바구니 주문을 일부 취소하고 나머지를 전부 취소해도 빠진 채 다시 담기지 않는다")
	@Test
	void cancel_whenCompletedCartOrderCanceled_keepsCartSubtracted() {
		Long buyer = saveMember();
		Long apple = saveProduct(APPLE_PRICE);
		Long pear = saveProduct(PEAR_PRICE);
		putInCart(buyer, apple, 5);
		putInCart(buyer, pear, 1);
		Attempt attempt = startCart(buyer, line(apple, 2, APPLE_PRICE), line(pear, 1, PEAR_PRICE));
		approve(attempt);
		Long appleItemId = orderPersistence.findItemIds(attempt.orderId()).get(0);

		cancelOrderUseCase.cancel(buyer, attempt.orderId(), "cancel-part-" + (++uniqueSuffix),
			List.of(new OrderCancelLine(appleItemId, 1)));
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));

		cancelOrderUseCase.cancel(buyer, attempt.orderId(), "cancel-rest-" + (++uniqueSuffix), List.of());

		assertThat(orderPersistence.getOrderStatusById(attempt.orderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(cartOf(buyer)).containsOnly(entry(apple, 3));
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private PaymentView approve(Attempt attempt) {
		return approvePaymentUseCase.approve(
			attempt.memberId(), attempt.paymentNumber(), "pg-key-" + (++uniqueSuffix), attempt.amount());
	}

	private PaymentView get(Attempt attempt) {
		return getPaymentUseCase.get(attempt.memberId(), attempt.paymentNumber());
	}

	private Payment reload(Attempt attempt) {
		return paymentPersistence.findByPaymentNumber(attempt.paymentNumber()).orElseThrow();
	}

	/** 결제사 조회가 이 시도를 승인된 결제로 답하게 한다 */
	private void answerLookupApproved(Attempt attempt) {
		gateway.answerLookup(pgPaymentKey ->
			lookupApproved(attempt.paymentNumber(), pgPaymentKey, attempt.amount(), PgMethod.CARD, false));
	}

	/** 승인을 부르고 답을 기다리는 시도도 집을 만큼 지난 때에 대사를 돌린다 */
	private void reconcileAfterOneMinute() {
		now.set(LocalDateTime.now().plusMinutes(1));
		reconcilePaymentUseCase.reconcile();
		now.set(null);
	}

	private Attempt startCart(Long memberId, OrderLine... lines) {
		return startOrder(cartOrder(memberId, lines));
	}

	private Attempt startDirect(Long memberId, OrderLine... lines) {
		return startOrder(directOrder(memberId, lines));
	}

	private Attempt startOrder(Order order) {
		Order saved = orderPersistence.saveAndFlush(order);
		PaymentView started = start(saved.getMemberId(), saved.getId());
		return new Attempt(saved.getMemberId(), saved.getId(), started.paymentNumber(), saved.getTotalPrice());
	}

	private PaymentView start(Long memberId, Long orderId) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			memberId, orderId, PaymentPg.TOSSPAYMENTS, "idem-" + (++uniqueSuffix)));
	}

	private Long saveMember() {
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("cart-removal-" + (++uniqueSuffix) + "@example.com"), "password123",
			MemberUsername.from("cart-user"))).getId();
	}

	private Long saveProduct(int price) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), price, null, null, ProductStatus.ON_SALE));
		stockPersistence.save(Stock.create(product.getId(), STOCK));
		return product.getId();
	}

	private void putInCart(Long memberId, Long productId, int quantity) {
		cartPersistence.save(CartItem.create(memberId, productId, quantity));
	}

	private Map<Long, Integer> cartOf(Long memberId) {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(memberId).stream()
			.collect(Collectors.toMap(CartItem::getProductId, CartItem::getQuantity));
	}

	private static CartItemAddRequest addRequest(Long productId, int quantity) {
		CartItemAddRequest request = new CartItemAddRequest();
		ReflectionTestUtils.setField(request, "productId", productId);
		ReflectionTestUtils.setField(request, "quantity", quantity);
		return request;
	}

	private static CartItemUpdateRequest updateRequest(int quantity) {
		CartItemUpdateRequest request = new CartItemUpdateRequest();
		ReflectionTestUtils.setField(request, "quantity", quantity);
		return request;
	}

	private record Attempt(Long memberId, Long orderId, String paymentNumber, long amount) {
	}
}
