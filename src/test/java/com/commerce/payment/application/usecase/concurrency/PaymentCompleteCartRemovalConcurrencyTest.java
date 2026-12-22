package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.cartOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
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
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.ResolveLookupUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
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
 * 결제 완료의 장바구니 빼기가 회원의 장바구니 변경이나 같은 시도의 다른 확정, 다른 빼기와 겹쳐도 하나씩 차례로
 * 처리한 것과 같은지 실제 DB에서 본다.
 *
 * <p>먼저 장바구니 상품을 잠근 쪽이 커밋할 때까지 다른 쪽이 기다린다. 어느 쪽이 먼저인지에 따라 결과가 갈리는 곳은
 * 한쪽을 잠근 채 세워 두고 다른 쪽이 기다리기 시작한 것을 확인해 두 순서를 모두 만들고, 나머지는 함께 시작해 차례로
 * 처리한 결과 가운데 하나인지만 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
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
class PaymentCompleteCartRemovalConcurrencyTest {

	private static final int UNIT_PRICE = 1_000;
	private static final int STOCK = 50;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private ResolveLookupUseCase resolveLookupUseCase;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemsUseCase removeCartItemsUseCase;

	@Autowired
	private CartItemSubtractor cartItemSubtractor;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@MockitoSpyBean
	private CartItemRepository cartItemRepository;

	@MockitoSpyBean
	private PaymentApprovalService paymentApprovalService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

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

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, cartPersistence,
			memberPersistence, productPersistence, stockPersistence, orderPersistence
		);
	}

	// ── 회원의 장바구니 변경과 빼기 ───────────────────────────────

	@DisplayName("결제 완료가 먼저 잠갔으면 장바구니 변경은 그 커밋을 기다린 뒤 뺀 수량에서 처리된다. 더 담기는 뺀 수량에 더하고 수량 바꾸기는 그 값이 되며 삭제는 지운다")
	@Test
	void cartChange_whenCompletionLocksFirst_waitsAndAppliesToSubtractedQuantity() throws InterruptedException {
		assertCompletionThenChange(5, CartChange.ADD_THREE, 6, null);
		assertCompletionThenChange(5, CartChange.SET_FOUR, 4, null);
		assertCompletionThenChange(5, CartChange.REMOVE, null, null);
	}

	@DisplayName("결제 완료가 상품을 장바구니에서 없앴으면 기다리던 더 담기는 새로 담고, 수량 바꾸기는 없는 상품의 거부를 받으며, 삭제는 성공한다")
	@Test
	void cartChange_whenCompletionRemovedItemFirst_appliesAsIfItemAbsent() throws InterruptedException {
		assertCompletionThenChange(2, CartChange.ADD_THREE, 3, null);
		assertCompletionThenChange(2, CartChange.SET_FOUR, null, CartErrorCode.CART_ITEM_NOT_FOUND);
		assertCompletionThenChange(2, CartChange.REMOVE, null, null);
	}

	@DisplayName("장바구니 변경이 먼저 잠갔으면 결제 완료는 그 커밋을 기다린 뒤 바뀐 수량에서 주문 수량을 뺀다")
	@Test
	void completion_whenCartChangeLocksFirst_waitsAndSubtractsFromChangedQuantity() throws InterruptedException {
		assertChangeThenCompletion(5, CartChange.ADD_THREE, 6);
		assertChangeThenCompletion(5, CartChange.SET_FOUR, 2);
		assertChangeThenCompletion(5, CartChange.REMOVE, null);
		assertChangeThenCompletion(2, CartChange.ADD_THREE, 3);
		assertChangeThenCompletion(2, CartChange.SET_FOUR, 2);
	}

	@DisplayName("결제 완료와 장바구니 변경을 함께 시작해도 결과는 둘을 차례로 처리한 것 가운데 하나이고 서버 오류가 없다")
	@Test
	void cartChange_whenStartedTogetherWithCompletion_endsAsSomeSerialOrder() throws InterruptedException {
		for (int round = 0; round < 5; round++) {
			Fixture added = race(5, CartChange.ADD_THREE);
			assertThat(cartOf(added)).containsOnly(entry(added.productId(), 6));

			Fixture set = race(5, CartChange.SET_FOUR);
			assertThat(cartOf(set).get(set.productId())).isIn(4, 2);

			Fixture removed = race(5, CartChange.REMOVE);
			assertThat(cartOf(removed)).isEmpty();
		}
	}

	// ── 같은 시도의 확정이 겹침 ──────────────────────────────────

	@DisplayName("장바구니 주문의 같은 시도 완료를 승인 응답 반영과 대사가 함께 확정해도 진 쪽이 먼저 읽었든 나중에 읽었든 장바구니에서 한 번만 빠진다")
	@Test
	void confirm_whenApprovalAnswerAndReconcileOverlap_subtractsOnce() throws InterruptedException {
		for (boolean loserReadsFirst : new boolean[] {true, false}) {
			Fixture fixture = inProgressCartAttempt(5, 2);
			PgApproval approval = PgApproval.of(fixture.paymentNumber(), fixture.key(), UNIT_PRICE * 2L,
				PgMethod.CARD, "tx-" + fixture.paymentNumber());
			gateway.answerLookup(
				lookupApproved(fixture.paymentNumber(), fixture.key(), UNIT_PRICE * 2L, PgMethod.CARD, false));

			raceConfirm(loserReadsFirst,
				() -> resolveLookupUseCase.resolve(fixture.paymentId(), fixture.key(), PgCallSource.BATCH),
				() -> resolveLookupUseCase.apply(fixture.paymentId(), PgLookupAnswer.approved(approval, null, false),
					LocalDateTime.now()));

			assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getStatus())
				.isEqualTo(PaymentStatus.SUCCEEDED);
			assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.PAID);
			assertThat(cartOf(fixture)).containsOnly(entry(fixture.productId(), 3));
		}
	}

	// ── 다른 빼기와 겹침 ─────────────────────────────────────────

	@DisplayName("같은 회원의 같은 상품을 두 결제 완료가 함께 빼도 두 주문 수량의 합만큼 빠진다")
	@Test
	void subtract_whenTwoCompletionsOverlap_subtractsSumOfQuantities() throws InterruptedException {
		for (int round = 0; round < 5; round++) {
			Long memberId = saveMember();
			Long productId = saveProduct();
			cartPersistence.save(CartItem.create(memberId, productId, 5));

			ConcurrentLinkedQueue<Throwable> errors = runTogether(
				() -> transactionTemplate.executeWithoutResult(
					status -> cartItemSubtractor.subtract(memberId, Map.of(productId, 2))),
				() -> transactionTemplate.executeWithoutResult(
					status -> cartItemSubtractor.subtract(memberId, Map.of(productId, 1))));

			assertThat(errors).isEmpty();
			assertThat(cartOf(memberId)).containsOnly(entry(productId, 2));
		}
	}

	// ── 순서 만들기 ──────────────────────────────────────────────

	private enum CartChange {
		ADD_THREE,
		SET_FOUR,
		REMOVE
	}

	/**
	 * 그 상품 2개를 장바구니 주문한 결제의 완료를 장바구니 상품을 잠근 채 세워 두고 장바구니 변경을 보낸다.
	 *
	 * @param expectedQuantity 끝난 뒤 그 상품의 장바구니 수량. 없어야 하면 null
	 */
	private void assertCompletionThenChange(int inCart, CartChange change, Integer expectedQuantity,
		CartErrorCode expectedRejection) throws InterruptedException {
		Fixture fixture = readyCartAttempt(inCart, 2);
		Gate gate = new Gate();
		willAnswer(gate::pauseAfter).given(cartItemRepository).findAllByMemberIdAndProductIdInForUpdate(any(), any());
		AtomicReference<PaymentView> completed = new AtomicReference<>();
		AtomicReference<Throwable> completionError = new AtomicReference<>();
		AtomicReference<Throwable> changeError = new AtomicReference<>();
		Thread completion = thread(() -> completed.set(approve(fixture)), completionError);
		Thread changer = thread(() -> apply(fixture, change), changeError);

		overlap(gate, completion, changer);

		assertThat(completionError.get()).isNull();
		assertThat(completed.get().status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		if (expectedRejection == null) {
			assertThat(changeError.get()).isNull();
		} else {
			assertThat(changeError.get()).isInstanceOfSatisfying(CartException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(expectedRejection));
		}
		assertCartQuantity(fixture, expectedQuantity);
	}

	/** 장바구니 변경을 그 상품을 바꾼 채 커밋하지 않고 세워 두고, 그 상품 2개를 장바구니 주문한 결제를 완료한다 */
	private void assertChangeThenCompletion(int inCart, CartChange change, Integer expectedQuantity)
		throws InterruptedException {
		Fixture fixture = readyCartAttempt(inCart, 2);
		Gate gate = new Gate();
		willAnswer(gate::pauseAfter).given(cartItemRepository).addQuantity(any(), any(), anyInt());
		willAnswer(gate::pauseAfter).given(cartItemRepository).changeQuantity(any(), any(), anyInt());
		willAnswer(gate::pauseAfter).given(cartItemRepository).deleteAll(any(), any());
		AtomicReference<PaymentView> completed = new AtomicReference<>();
		AtomicReference<Throwable> completionError = new AtomicReference<>();
		AtomicReference<Throwable> changeError = new AtomicReference<>();
		Thread changer = thread(() -> apply(fixture, change), changeError);
		Thread completion = thread(() -> completed.set(approve(fixture)), completionError);

		overlap(gate, changer, completion);

		assertThat(changeError.get()).isNull();
		assertThat(completionError.get()).isNull();
		assertThat(completed.get().status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertCartQuantity(fixture, expectedQuantity);
	}

	/** 앞선 쪽이 장바구니 상품을 잠근 채 서면 뒤쪽을 보내고, 뒤쪽이 그 잠금을 기다리기 시작한 뒤 앞선 쪽을 잇는다 */
	private void overlap(Gate gate, Thread earlier, Thread later) throws InterruptedException {
		gate.paused = earlier;
		earlier.start();
		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		later.start();
		await("뒤쪽이 장바구니 상품의 잠금을 기다리기 시작한다")
			.atMost(Duration.ofSeconds(WAIT_SECONDS))
			.pollInterval(Duration.ofMillis(50))
			.until(cartPersistence::hasLockWaiter);
		gate.release.countDown();

		for (Thread thread : List.of(earlier, later)) {
			thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
			assertThat(thread.isAlive()).isFalse();
		}
	}

	private static Thread thread(Runnable task, AtomicReference<Throwable> error) {
		return new Thread(() -> {
			try {
				task.run();
			} catch (Throwable ex) {
				error.set(ex);
			}
		});
	}

	private void assertCartQuantity(Fixture fixture, Integer expectedQuantity) {
		assertThat(cartOf(fixture)).isEqualTo(
			expectedQuantity == null ? Map.of() : Map.of(fixture.productId(), expectedQuantity));
	}

	/** 그 상품 2개를 장바구니 주문한 결제의 완료와 장바구니 변경을 함께 시작한다 */
	private Fixture race(int inCart, CartChange change) throws InterruptedException {
		Fixture fixture = readyCartAttempt(inCart, 2);
		AtomicReference<PaymentView> completed = new AtomicReference<>();

		ConcurrentLinkedQueue<Throwable> errors = runTogether(
			() -> completed.set(approve(fixture)),
			() -> apply(fixture, change));

		assertThat(errors).isEmpty();
		assertThat(completed.get().status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		return fixture;
	}

	/** 진 쪽은 확정 트랜잭션에 들어가기 직전에 세운다. 안에서 세우면 주문 행 락을 쥔 채 서서 이긴 쪽이 기다린다 */
	private void raceConfirm(boolean loserReadsFirst, Runnable winner, Runnable loserCall)
		throws InterruptedException {
		if (!loserReadsFirst) {
			winner.run();
			loserCall.run();
			return;
		}

		Gate gate = new Gate();
		willAnswer(gate::pauseBefore).given(paymentApprovalService).complete(any(), any(), any());
		AtomicReference<Throwable> thrown = new AtomicReference<>();
		Thread loser = new Thread(() -> {
			try {
				loserCall.run();
			} catch (Throwable ex) {
				thrown.set(ex);
			}
		});
		gate.paused = loser;
		loser.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		winner.run();
		gate.release.countDown();
		loser.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertThat(thrown.get()).isNull();
	}

	private ConcurrentLinkedQueue<Throwable> runTogether(Runnable... tasks) throws InterruptedException {
		ExecutorService executor = Executors.newFixedThreadPool(tasks.length);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(tasks.length);
		ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
		try {
			for (Runnable task : tasks) {
				executor.submit(() -> {
					try {
						start.await();
						task.run();
					} catch (Throwable ex) {
						errors.add(ex);
					} finally {
						done.countDown();
					}
				});
			}
			start.countDown();
			assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		} finally {
			executor.shutdownNow();
		}
		return errors;
	}

	private void apply(Fixture fixture, CartChange change) {
		switch (change) {
			case ADD_THREE -> addCartItemUseCase.add(CartItemAddCommand.builder()
				.memberId(fixture.memberId()).productId(fixture.productId()).quantity(3).build());
			case SET_FOUR -> updateCartItemQuantityUseCase.update(fixture.memberId(), fixture.productId(), 4);
			case REMOVE -> removeCartItemsUseCase.remove(fixture.memberId(), List.of(fixture.productId()));
		}
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private PaymentView approve(Fixture fixture) {
		return approvePaymentUseCase.approve(fixture.memberId(), fixture.paymentNumber(),
			"pg-key-" + uniqueSuffix.incrementAndGet(), fixture.amount());
	}

	/** 장바구니에 그만큼 담고 그 가운데 주문 수량만큼 장바구니 주문해 결제를 시작한 시도 */
	private Fixture readyCartAttempt(int inCart, int ordered) {
		Long memberId = saveMember();
		Long productId = saveProduct();
		cartPersistence.save(CartItem.create(memberId, productId, inCart));
		Order order = orderPersistence.saveAndFlush(cartOrder(memberId, line(productId, ordered, UNIT_PRICE)));
		String paymentNumber = startPaymentUseCase.start(new StartPaymentCommand(
			memberId, order.getId(), PaymentPg.TOSSPAYMENTS, "idem-" + uniqueSuffix.incrementAndGet())).paymentNumber();
		Long paymentId = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow().getId();
		return new Fixture(memberId, productId, order.getId(), paymentId, paymentNumber, null, order.getTotalPrice());
	}

	/** 승인을 불러 답을 기다리는 시도 */
	private Fixture inProgressCartAttempt(int inCart, int ordered) {
		Fixture ready = readyCartAttempt(inCart, ordered);
		String key = "pg-key-" + uniqueSuffix.incrementAndGet();
		paymentService.markInProgress(ready.paymentId(), key, LocalDateTime.now().minusMinutes(5));
		return new Fixture(ready.memberId(), ready.productId(), ready.orderId(), ready.paymentId(),
			ready.paymentNumber(), key, ready.amount());
	}

	private Long saveMember() {
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("cart-race-" + uniqueSuffix.incrementAndGet() + "@example.com"), "password123",
			MemberUsername.from("race-user"))).getId();
	}

	private Long saveProduct() {
		Long productId = productPersistence.save(Product.create(
			"상품-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, STOCK));
		return productId;
	}

	private Map<Long, Integer> cartOf(Fixture fixture) {
		return cartOf(fixture.memberId());
	}

	private Map<Long, Integer> cartOf(Long memberId) {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(memberId).stream()
			.collect(Collectors.toMap(CartItem::getProductId, CartItem::getQuantity));
	}

	private record Fixture(
		Long memberId,
		Long productId,
		Long orderId,
		Long paymentId,
		String paymentNumber,
		String key,
		long amount
	) {
	}

	/** 정한 스레드가 처음 닿을 때만 선다 */
	private static final class Gate {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private volatile Thread paused;

		private Object pauseBefore(InvocationOnMock invocation) throws Throwable {
			awaitIfFirst();
			return invocation.callRealMethod();
		}

		private Object pauseAfter(InvocationOnMock invocation) throws Throwable {
			Object result = invocation.callRealMethod();
			awaitIfFirst();
			return result;
		}

		private void awaitIfFirst() throws InterruptedException {
			if (Thread.currentThread() == paused && reached.getCount() > 0) {
				reached.countDown();
				release.await(WAIT_SECONDS, TimeUnit.SECONDS);
			}
		}
	}
}
