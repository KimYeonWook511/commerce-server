package com.commerce.order.application.usecase.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.application.usecase.AbandonOrderUseCase;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.GetPaymentUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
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
 * 기존 주문 포기가 같은 주문의 다른 포기, 승인 요청, 주문 만료, 결제 시작과 겹칠 때와, 진행 중 자리 인덱스에서 이웃한
 * 회원의 주문 생성과 겹칠 때를 실제 DB에서 본다. 누가 이기는지는 단언하지 않고 어느 쪽이 이겨도 지켜지는 결과를
 * 단언한다. 순서가 답을 가르는 경우는 한쪽을 첫 쓰기 앞뒤에 세워 그 순서를 만든다.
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
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class AbandonOrderUseCaseConcurrencyTest {

	/** 세워 둘 흐름을 이 이름의 스레드로 돌려, 대역이 그 흐름만 세워 두게 한다 */
	private static final String PAUSED = "abandon-race-paused";
	/** 세워 둔 흐름과 겹칠 흐름. 대역이 이 흐름이 겹치는 자리에 닿았음을 알린다 */
	private static final String COUNTERPART = "abandon-race-counterpart";

	private static final int UNIT_PRICE = 5_000;
	private static final int STOCK = 10;
	private static final int ROUNDS = 5;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private AbandonOrderUseCase abandonOrderUseCase;

	@Autowired
	private CreateOrderUseCase createOrderUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	/** 포기가 결제 시도를 읽은 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	/** 주문 행 잠금과 자리 쓰기 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private OrderRepository orderRepository;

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
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway gateway;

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
			pgCallLogPersistence, refundPersistence, paymentPersistence, memberPersistence, productPersistence,
			stockPersistence, orderPersistence, outboxPersistence
		);
	}

	@DisplayName("같은 주문에 포기를 동시에 여러 번 보내도 모두 취소를 받고 재고는 한 번만 돌아온다")
	@Test
	void abandon_whenSentConcurrently_allCanceledAndRestoredOnce() throws InterruptedException {
		Fixture fixture = orderWithReadyAttempt();
		int threadCount = 5;
		List<Supplier<Object>> abandons = new ArrayList<>();
		for (int i = 0; i < threadCount; i++) {
			abandons.add(() -> abandonOrderUseCase.abandon(fixture.memberId(), fixture.orderId()));
		}

		List<Object> outcomes = runConcurrently(abandons);

		assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome)
			.isEqualTo(new OrderAbandonResult(fixture.orderId(), OrderStatus.CANCELED)));
		assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(stockOf(fixture.productId())).isEqualTo(STOCK);
		Payment closed = paymentPersistence.findByPaymentNumber(fixture.paymentNumber()).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_ABANDONED);
	}

	@DisplayName("포기와 승인 요청이 겹치면 취소·재고 복구·승인 호출 없음이거나, 포기가 확인 중·결제 완료 거부를 받고 재고가 그대로인 결제 완료다")
	@Test
	void abandonAndApprove_whenConcurrent_endInOneOfTwoOutcomes() throws InterruptedException {
		for (int round = 0; round < ROUNDS; round++) {
			Fixture fixture = orderWithReadyAttempt();

			List<Object> outcomes = runConcurrently(List.of(
				() -> abandonOrderUseCase.abandon(fixture.memberId(), fixture.orderId()),
				() -> approvePaymentUseCase.approve(
					fixture.memberId(), fixture.paymentNumber(), "pk-" + fixture.paymentNumber(), UNIT_PRICE)));

			Object abandon = outcomes.get(0);
			Object approval = outcomes.get(1);
			if (abandon instanceof OrderAbandonResult result) {
				assertThat(result.status()).isEqualTo(OrderStatus.CANCELED);
				assertPaymentRejected(approval, PaymentErrorCode.ORDER_NOT_PAYABLE);
				assertThat(gateway.approvePaymentNumbers()).doesNotContain(fixture.paymentNumber());
				assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);
				assertThat(stockOf(fixture.productId())).isEqualTo(STOCK);
			} else {
				assertThat(abandon).isInstanceOfSatisfying(OrderException.class, ex -> assertThat(ex.getErrorCode())
					.isIn(OrderErrorCode.ABANDON_PAYMENT_RESULT_PENDING, OrderErrorCode.ABANDON_ORDER_ALREADY_PAID));
				assertThat(approval).isInstanceOfSatisfying(PaymentView.class,
					view -> assertThat(view.status()).isEqualTo(VisibleState.Status.SUCCEEDED));
				assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.PAID);
				assertThat(stockOf(fixture.productId())).isEqualTo(STOCK - 1);
			}
		}
	}

	@DisplayName("포기와 주문 만료가 겹쳐도 주문은 취소이고 재고는 포기나 만료 어느 한쪽으로 한 번만 돌아온다")
	@Test
	void abandonAndExpire_whenConcurrent_canceledAndRestoredOnce() throws InterruptedException {
		for (int round = 0; round < ROUNDS; round++) {
			Fixture fixture = orderWithReadyAttempt();
			long outboxBefore = outboxPersistence.count();

			List<Object> outcomes = runConcurrently(List.of(
				() -> abandonOrderUseCase.abandon(fixture.memberId(), fixture.orderId()),
				() -> expireOrderService.expireOrder(
					fixture.orderId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()))));

			assertThat(outcomes.get(0)).isEqualTo(new OrderAbandonResult(fixture.orderId(), OrderStatus.CANCELED));
			assertThat(outcomes.get(1)).isInstanceOf(Boolean.class);
			boolean expired = (Boolean)outcomes.get(1);
			assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);
			Payment closed = paymentPersistence.findByPaymentNumber(fixture.paymentNumber()).orElseThrow();
			assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
			if (expired) {
				// 만료가 이겼다. 재고는 outbox 이벤트로만 돌아오고 포기는 아무것도 바꾸지 않았다.
				assertThat(outboxPersistence.count()).isEqualTo(outboxBefore + 1);
				assertThat(stockOf(fixture.productId())).isEqualTo(STOCK - 1);
				assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
			} else {
				assertThat(outboxPersistence.count()).isEqualTo(outboxBefore);
				assertThat(stockOf(fixture.productId())).isEqualTo(STOCK);
				assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_ABANDONED);
			}
		}
	}

	@DisplayName("포기와 같은 주문의 결제 시작이 겹쳐도 주문은 취소이고 재고는 한 번 돌아오며, 남은 시도는 모두 중단으로 보이고 승인 요청은 결제할 수 없다는 거부라 결제사를 부르지 않는다")
	@Test
	void abandonAndStart_whenConcurrent_leavesNoPayableAttempt() throws InterruptedException {
		for (int round = 0; round < ROUNDS; round++) {
			// 앞 시도가 결제 대기라, 새 결제 시작이 그 시도를 닫는 쓰기와 포기가 그 시도를 닫는 쓰기가 부딪힌다.
			Fixture fixture = orderWithReadyAttempt();

			List<Object> outcomes = runConcurrently(List.of(
				() -> abandonOrderUseCase.abandon(fixture.memberId(), fixture.orderId()),
				() -> start(fixture)));

			assertThat(outcomes.get(0)).isEqualTo(new OrderAbandonResult(fixture.orderId(), OrderStatus.CANCELED));
			if (!(outcomes.get(1) instanceof PaymentView)) {
				assertPaymentRejected(outcomes.get(1), PaymentErrorCode.ORDER_NOT_PAYABLE);
			}
			assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);
			assertThat(stockOf(fixture.productId())).isEqualTo(STOCK);
			assertNoPayableAttempt(fixture);
		}
	}

	@DisplayName("결제 시작이 포기의 결제 조회 뒤에 커밋되고 그 시도의 승인 요청이 포기 커밋 전에 와도, 승인 요청은 포기 커밋을 기다려 결제할 수 없다는 거부를 받고 결제사를 부르지 않는다")
	@Test
	void abandon_whenStartCommitsAfterAbandonReadPaymentAndApprovalArrivesBeforeCommit_rejectsApproval()
		throws InterruptedException {
		Fixture fixture = orderWithoutAttempt();
		Gate gate = new Gate();
		willAnswer(gate.pauseAfter()).given(paymentRepository).findActiveByOrderId(anyLong());
		willAnswer(gate.signalBefore()).given(orderRepository).findByIdForUpdate(anyLong());

		Thread abandon = gate.startPaused(() -> abandonOrderUseCase.abandon(fixture.memberId(), fixture.orderId()));
		assertThat(gate.paused.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		PaymentView started = start(fixture);
		Thread approval = gate.startCounterpart(() -> approvePaymentUseCase.approve(
			fixture.memberId(), started.paymentNumber(), "pk-" + started.paymentNumber(), UNIT_PRICE));
		// 승인 요청이 주문 행 잠금을 부르기 직전에 포기를 이어 간다. 잠금 요청이 포기 커밋 뒤에 닿아도 답은 같다.
		assertThat(gate.counterpartArrived.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		gate.resume.countDown();
		abandon.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		approval.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		assertThat(gate.resumedBySignal).isTrue();
		assertThat(started.status()).isEqualTo(VisibleState.Status.READY);
		assertThat(gate.pausedOutcome.get())
			.isEqualTo(new OrderAbandonResult(fixture.orderId(), OrderStatus.CANCELED));
		assertPaymentRejected(gate.counterpartOutcome.get(), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(stockOf(fixture.productId())).isEqualTo(STOCK);
		assertNoPayableAttempt(fixture);
	}

	@DisplayName("옛 주문을 만료 처리하며 새 주문을 넣은 회원이 커밋하기 전에, 진행 중 자리 인덱스에서 이웃한 회원이 같은 상품 주문을 포기해도 데드락 없이 둘 다 끝난다")
	@Test
	void abandon_whenNeighborCreatesOrderReplacingExpiredOne_bothFinishWithoutDeadlock() throws InterruptedException {
		Neighbors neighbors = neighbors();
		Gate gate = new Gate();
		willAnswer(gate.pauseAfter()).given(orderRepository).save(any(Order.class));
		willAnswer(gate.signalBefore()).given(orderRepository).saveChecked(any(Order.class));

		Race race = gate.race(() -> createOrderUseCase.createOrder(neighbors.creation()),
			() -> abandonOrderUseCase.abandon(neighbors.abandoningMemberId(), neighbors.abandonedOrderId()));

		race.assertBothFinished();
		assertNeighborsFinished(neighbors, race.paused(), race.counterpart());
	}

	@DisplayName("이웃한 회원이 포기로 자리를 비우고 커밋하기 전에, 옛 주문을 만료 처리하며 같은 상품을 주문해도 데드락 없이 둘 다 끝난다")
	@Test
	void abandon_whenNeighborCreatesOrderBeforeAbandonCommits_bothFinishWithoutDeadlock()
		throws InterruptedException {
		Neighbors neighbors = neighbors();
		Gate gate = new Gate();
		Answer<Object> pauseOrSignal = gate.pauseAfterOrSignalBefore();
		willAnswer(pauseOrSignal).given(orderRepository).saveChecked(any(Order.class));
		willAnswer(gate.signalBefore()).given(orderRepository).save(any(Order.class));

		Race race = gate.race(
			() -> abandonOrderUseCase.abandon(neighbors.abandoningMemberId(), neighbors.abandonedOrderId()),
			() -> createOrderUseCase.createOrder(neighbors.creation()));

		race.assertBothFinished();
		assertNeighborsFinished(neighbors, race.counterpart(), race.paused());
	}

	// ── 확인 ──

	/** 그 주문의 시도는 모두 중단으로 보이고, 승인 요청은 결제할 수 없다는 거부이며 결제사를 부르지 않는다 */
	private void assertNoPayableAttempt(Fixture fixture) {
		List<String> paymentNumbers = paymentPersistence.findAll().stream()
			.filter(payment -> payment.getOrderId().equals(fixture.orderId()))
			.map(Payment::getPaymentNumber)
			.toList();
		assertThat(paymentNumbers).isNotEmpty();
		for (String paymentNumber : paymentNumbers) {
			assertThat(getPaymentUseCase.get(fixture.memberId(), paymentNumber).status())
				.isEqualTo(VisibleState.Status.EXPIRED);
			Object approval = outcomeOf(() -> approvePaymentUseCase.approve(
				fixture.memberId(), paymentNumber, "pk-" + paymentNumber, UNIT_PRICE));
			assertPaymentRejected(approval, PaymentErrorCode.ORDER_NOT_PAYABLE);
		}
		assertThat(gateway.approvePaymentNumbers()).doesNotContainAnyElementsOf(paymentNumbers);
	}

	private void assertNeighborsFinished(Neighbors neighbors, Object creation, Object abandon) {
		assertThat(abandon).isEqualTo(new OrderAbandonResult(neighbors.abandonedOrderId(), OrderStatus.CANCELED));
		assertThat(creation).isInstanceOf(OrderCreateResult.class);
		Long createdOrderId = ((OrderCreateResult)creation).getOrderId();
		assertThat(orderPersistence.findInProgressOrderId(neighbors.creatingMemberId())).contains(createdOrderId);
		assertThat(orderPersistence.getOrderStatusById(neighbors.expiredOrderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(orderPersistence.findInProgressOrderId(neighbors.abandoningMemberId())).isEmpty();
		assertThat(orderPersistence.getOrderStatusById(neighbors.abandonedOrderId())).isEqualTo(OrderStatus.CANCELED);
		// 옛 주문 -1, 이웃 주문 -1, 새 주문 -1, 포기 +1. 만료한 옛 주문의 재고는 outbox 이벤트로 돌아온다.
		assertThat(stockOf(neighbors.productId())).isEqualTo(STOCK - 2);
		assertThat(outboxPersistence.count()).isEqualTo(1);
	}

	private static void assertPaymentRejected(Object outcome, PaymentErrorCode code) {
		assertThat(outcome).isInstanceOfSatisfying(PaymentException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(code));
	}

	// ── 준비 ──

	private record Fixture(Long memberId, Long productId, Long orderId, String paymentNumber) {
	}

	/** 수량 1의 결제 전 주문과 그 결제 대기 시도 */
	private Fixture orderWithReadyAttempt() {
		Fixture fixture = orderWithoutAttempt();
		PaymentView started = start(fixture);
		return new Fixture(fixture.memberId(), fixture.productId(), fixture.orderId(), started.paymentNumber());
	}

	private Fixture orderWithoutAttempt() {
		Long memberId = newMemberId();
		Long productId = newProductId();
		Long orderId = createOrderUseCase.createOrder(command(memberId, productId)).getOrderId();
		return new Fixture(memberId, productId, orderId, null);
	}

	/**
	 * 같은 상품을 주문한 두 회원. 먼저 만든 회원은 만료 시점이 지난 옛 주문을 갖고 새 주문을 만들 참이고, 바로 뒤에 만든
	 * 회원은 진행 중인 주문을 포기할 참이다. 회원 번호가 이웃해 진행 중 자리 인덱스에서 둘의 항목이 붙어 있다.
	 */
	private Neighbors neighbors() {
		Long productId = newProductId();
		Long creatingMemberId = newMemberId();
		Long abandoningMemberId = newMemberId();
		Long expiredOrderId = createOrderUseCase.createOrder(command(creatingMemberId, productId)).getOrderId();
		orderPersistence.moveCreatedAt(expiredOrderId,
			orderPaymentDeadline.latestExpiredCreatedAt(LocalDateTime.now()));
		Long abandonedOrderId = createOrderUseCase.createOrder(command(abandoningMemberId, productId)).getOrderId();
		return new Neighbors(productId, creatingMemberId, expiredOrderId, command(creatingMemberId, productId),
			abandoningMemberId, abandonedOrderId);
	}

	private record Neighbors(Long productId, Long creatingMemberId, Long expiredOrderId, OrderCreateCommand creation,
		Long abandoningMemberId, Long abandonedOrderId) {
	}

	private PaymentView start(Fixture fixture) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			fixture.memberId(), fixture.orderId(), PaymentPg.TOSSPAYMENTS, "pay-" + UUID.randomUUID()));
	}

	private static OrderCreateCommand command(Long memberId, Long productId) {
		return OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey(UUID.randomUUID().toString())
			.items(List.of(OrderCreateItem.builder().productId(productId).quantity(1).build()))
			.expectedAmount(UNIT_PRICE)
			.orderSource(OrderSource.DIRECT)
			.build();
	}

	private int stockOf(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	private Long newMemberId() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("abandon-race-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u" + suffix))).getId();
	}

	private Long newProductId() {
		Long productId = productPersistence.save(
			Product.create("abandon-race-" + UUID.randomUUID(), UNIT_PRICE, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, STOCK));
		return productId;
	}

	// ── 실행 ──

	private static Object outcomeOf(Supplier<?> flow) {
		try {
			return flow.get();
		} catch (Throwable ex) {
			return ex;
		}
	}

	/** 흐름마다 스레드 하나로 동시에 시작하고, 넘긴 순서대로 결과나 던진 예외를 돌려준다 */
	private static List<Object> runConcurrently(List<Supplier<Object>> flows) throws InterruptedException {
		int count = flows.size();
		CountDownLatch ready = new CountDownLatch(count);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(count);
		Object[] outcomes = new Object[count];
		ExecutorService executor = Executors.newFixedThreadPool(count);
		for (int i = 0; i < count; i++) {
			int index = i;
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					outcomes[index] = flows.get(index).get();
				} catch (Throwable ex) {
					outcomes[index] = ex;
				} finally {
					done.countDown();
				}
			});
		}
		ready.await();
		start.countDown();
		assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
		executor.shutdown();
		return Arrays.asList(outcomes);
	}

	/**
	 * 한 흐름을 대역이 잡은 호출 직후에 세워 두고, 다른 흐름이 겹치는 자리에 닿으면 세운 흐름을 이어 간다. 응답은 진짜
	 * 컴포넌트가 정하고 여기서는 순서만 만든다.
	 */
	private static final class Gate {

		private final CountDownLatch paused = new CountDownLatch(1);
		private final CountDownLatch resume = new CountDownLatch(1);
		private final CountDownLatch counterpartArrived = new CountDownLatch(1);
		/** 창이 실제로 열렸는지. 세운 흐름이 신호를 못 받고 그냥 지나가면 겹침이 서지 않는다 */
		private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		private final AtomicReference<Object> pausedOutcome = new AtomicReference<>();
		private final AtomicReference<Object> counterpartOutcome = new AtomicReference<>();

		private Answer<Object> pauseAfter() {
			return invocation -> {
				Object result = invocation.callRealMethod();
				pauseIfFirst();
				return result;
			};
		}

		private Answer<Object> signalBefore() {
			return invocation -> {
				signalIfCounterpart();
				return invocation.callRealMethod();
			};
		}

		private Answer<Object> pauseAfterOrSignalBefore() {
			return invocation -> {
				signalIfCounterpart();
				Object result = invocation.callRealMethod();
				pauseIfFirst();
				return result;
			};
		}

		private void pauseIfFirst() throws InterruptedException {
			if (PAUSED.equals(Thread.currentThread().getName()) && paused.getCount() > 0) {
				paused.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
		}

		private void signalIfCounterpart() {
			if (COUNTERPART.equals(Thread.currentThread().getName())) {
				counterpartArrived.countDown();
			}
		}

		private Thread startPaused(Supplier<?> flow) {
			return started(flow, pausedOutcome, PAUSED);
		}

		private Thread startCounterpart(Supplier<?> flow) {
			return started(flow, counterpartOutcome, COUNTERPART);
		}

		private static Thread started(Supplier<?> flow, AtomicReference<Object> outcome, String name) {
			Thread thread = new Thread(() -> outcome.set(outcomeOf(flow)), name);
			thread.start();
			return thread;
		}

		/** 세울 흐름을 세운 뒤 겹칠 흐름을 돌리고, 겹칠 흐름이 그 자리에 닿으면 세운 흐름을 이어 간다 */
		private Race race(Supplier<?> pausedFlow, Supplier<?> counterpartFlow) throws InterruptedException {
			Thread pausedThread = startPaused(pausedFlow);
			assertThat(paused.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
			Thread counterpartThread = startCounterpart(counterpartFlow);
			assertThat(counterpartArrived.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
			resume.countDown();
			pausedThread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS * 3));
			counterpartThread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS * 3));
			return new Race(resumedBySignal.get(), pausedOutcome.get(), counterpartOutcome.get());
		}
	}

	private record Race(boolean resumedBySignal, Object paused, Object counterpart) {

		/** 창이 열렸고, 두 흐름 모두 데드락이나 다른 오류 없이 답을 냈다 */
		private void assertBothFinished() {
			assertThat(resumedBySignal).isTrue();
			assertThat(Arrays.asList(paused, counterpart)).doesNotContainNull().noneMatch(Throwable.class::isInstance);
		}
	}
}
