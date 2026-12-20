package com.commerce.order.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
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
 * 주문 취소가 취소 멱등 키의 유일 제약이나 결제 행 낙관 락에 진 뒤 처음부터 다시 판정하는지를 실제 DB 위에서
 * 확인한다. 같은 주문끼리는 주문 행 잠금이 먼저 줄을 세워 이 두 경합에 닿지 않으므로, 유일 제약은 같은 회원의
 * 다른 주문으로, 결제 행은 같은 결제 행을 고치는 다른 흐름으로 만든다.
 *
 * <p>대역은 진짜 리포지토리를 부른 뒤 순서만 정한다. 무엇을 읽고 무엇에 부딪히는지는 진짜 DB가 정한다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class CancelOrderUseCaseContentionConcurrencyTest {

	private static final int UNIT_PRICE = 10_000;
	private static final long WAIT_SECONDS = 10;
	private static final String CANCEL_KEY = "shared-cancel-key";

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@Autowired
	private PaymentService paymentService;

	/** 회원 환불을 찾은 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private RefundRepository refundRepository;

	/** 취소할 결제를 읽은 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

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
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private final ExecutorService executor = Executors.newFixedThreadPool(2);

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUpPg() {
		// 받아들인 취소의 환불을 바로 보내므로 결제사가 답하게 한다. 이 테스트가 보는 경합과는 상관없다.
		FakePaymentGateway.delegatedFrom(paymentGatewayPort);
	}

	@AfterEach
	void tearDown() {
		executor.shutdownNow();
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	// ── 취소 멱등 키의 유일 제약 ──

	@DisplayName("같은 회원의 다른 주문이 같은 취소 멱등 키로 먼저 커밋하면 진 요청은 다시 판정해 키 충돌로 답하고 아무것도 바꾸지 않는다")
	@Test
	void cancel_whenOtherOrderCommitsSameKeyFirst_redecidesToKeyConflict() throws Exception {
		Long memberId = member();
		PaidOrder loser = paidOrder(memberId);
		PaidOrder winner = paidOrder(memberId);
		AtomicReference<Thread> paused = new AtomicReference<>();
		AtomicInteger lookupsByPaused = new AtomicInteger();
		CountDownLatch lookedUp = new CountDownLatch(1);
		CountDownLatch winnerCommitted = new CountDownLatch(1);
		willAnswer(invocation -> {
			Object found = invocation.callRealMethod();
			if (Thread.currentThread() == paused.get() && lookupsByPaused.incrementAndGet() == 1) {
				lookedUp.countDown();
				assertThat(winnerCommitted.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
			}
			return found;
		}).given(refundRepository).findMemberRefund(any(), any());

		Future<OrderCancelResult> losing = executor.submit(() -> {
			paused.set(Thread.currentThread());
			return cancel(memberId, loser);
		});
		assertThat(lookedUp.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		OrderCancelResult won = cancel(memberId, winner);
		winnerCommitted.countDown();

		assertThatThrownBy(() -> losing.get(WAIT_SECONDS, TimeUnit.SECONDS))
			.isInstanceOf(ExecutionException.class)
			.cause()
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_IDEMPOTENCY_KEY_CONFLICT));
		// 처음 판정은 유일 제약에 졌고, 다시 판정해 이긴 쪽의 환불을 읽었다.
		assertThat(lookupsByPaused).hasValue(2);
		assertThat(won.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(refundPersistence.findAll()).singleElement()
			.satisfies(refund -> assertThat(refund.getPaymentId()).isEqualTo(winner.paymentId()));
		assertUnchanged(loser);
	}

	@DisplayName("같은 회원의 두 주문에 같은 취소 멱등 키를 동시에 보내면 하나만 받아들여지고 다른 하나는 키 충돌로 답한다")
	@Test
	void cancel_whenSameKeyRacesOnTwoOrdersOfSameMember_acceptsOnlyOne() throws Exception {
		Long memberId = member();
		PaidOrder first = paidOrder(memberId);
		PaidOrder second = paidOrder(memberId);
		CountDownLatch start = new CountDownLatch(1);

		Future<OrderCancelResult> firstResult = executor.submit(() -> {
			start.await();
			return cancel(memberId, first);
		});
		Future<OrderCancelResult> secondResult = executor.submit(() -> {
			start.await();
			return cancel(memberId, second);
		});
		start.countDown();

		List<Outcome> outcomes = List.of(outcomeOf(firstResult), outcomeOf(secondResult));
		assertThat(outcomes).filteredOn(outcome -> outcome.result() != null).hasSize(1);
		assertThat(outcomes).filteredOn(outcome -> outcome.failure() != null).singleElement()
			.satisfies(outcome -> assertThat(outcome.failure())
				.isInstanceOfSatisfying(OrderException.class, ex ->
					assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_IDEMPOTENCY_KEY_CONFLICT)));
		assertThat(refundPersistence.findAll()).hasSize(1);
	}

	// ── 결제 행 낙관 락 ──

	@DisplayName("취소가 결제를 읽은 뒤 다른 흐름이 같은 결제 행을 고치면 다시 판정해 취소를 받아들인다")
	@Test
	void cancel_whenPaymentRowChangedOnce_redecidesAndAccepts() throws Exception {
		Long memberId = member();
		PaidOrder order = paidOrder(memberId);
		AtomicInteger reads = interfereAfterPaymentRead(order, 1);

		OrderCancelResult result = cancel(memberId, order);

		assertThat(reads).hasValue(2);
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(refundPersistence.findAll()).hasSize(1);
		assertThat(paymentPersistence.findById(order.paymentId()).orElseThrow().getRefundOpenedAmount())
			.isEqualTo(UNIT_PRICE);
		assertThat(stockOf(order)).isEqualTo(1);
	}

	@DisplayName("결제 행 경합에 세 번 모두 지면 서버 오류로 답하고 아무것도 바꾸지 않는다")
	@Test
	void cancel_whenPaymentRowChangedEveryRound_answersInternalErrorWithoutChanges() throws Exception {
		Long memberId = member();
		PaidOrder order = paidOrder(memberId);
		AtomicInteger reads = interfereAfterPaymentRead(order, Integer.MAX_VALUE);

		assertThatThrownBy(() -> cancel(memberId, order))
			.isInstanceOfSatisfying(OrderException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_PAYMENT_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
			});

		assertThat(reads).hasValue(3);
		assertThat(refundPersistence.findAll()).isEmpty();
		assertUnchanged(order);
	}

	// ── 헬퍼 ──

	/**
	 * 취소가 결제를 읽을 때마다 정한 횟수까지, 그 트랜잭션이 결제를 저장하기 전에 결제 통지 기록이 같은 결제
	 * 행을 고쳐 커밋하게 한다.
	 *
	 * @return 취소가 결제를 읽은 횟수
	 */
	private AtomicInteger interfereAfterPaymentRead(PaidOrder order, int times) {
		AtomicInteger reads = new AtomicInteger();
		willAnswer(invocation -> {
			Object payment = invocation.callRealMethod();
			if (reads.incrementAndGet() <= times) {
				executor.submit(() -> paymentService.recordNotified(order.paymentId(), LocalDateTime.now()))
					.get(WAIT_SECONDS, TimeUnit.SECONDS);
			}
			return payment;
		}).given(paymentRepository).findSucceededByMemberIdAndOrderId(any(), any());
		return reads;
	}

	private OrderCancelResult cancel(Long memberId, PaidOrder order) {
		return cancelOrderUseCase.cancel(memberId, order.orderId(), CANCEL_KEY, List.of());
	}

	private Outcome outcomeOf(Future<OrderCancelResult> future) throws Exception {
		try {
			return new Outcome(future.get(WAIT_SECONDS, TimeUnit.SECONDS), null);
		} catch (ExecutionException ex) {
			return new Outcome(null, ex.getCause());
		}
	}

	private void assertUnchanged(PaidOrder order) {
		assertThat(orderPersistence.getOrderStatusById(order.orderId())).isEqualTo(OrderStatus.PAID);
		assertThat(orderPersistence.getCancelledQuantity(order.orderItemId())).isZero();
		assertThat(stockOf(order)).isZero();
		assertThat(paymentPersistence.findById(order.paymentId()).orElseThrow().getRefundOpenedAmount()).isZero();
	}

	private int stockOf(PaidOrder order) {
		return stockPersistence.findByProductId(order.productId()).orElseThrow().getQuantity();
	}

	private Long member() {
		String suffix = uniqueSuffix.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 6);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("cancel-contention-" + suffix + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5)))).getId();
	}

	/** 1만원 상품 하나를 전액 승인한 주문. 상품 재고는 0이다 */
	private PaidOrder paidOrder(Long memberId) {
		int suffix = uniqueSuffix.incrementAndGet();
		Product product = productPersistence.save(Product.create(
			"상품-" + UUID.randomUUID().toString().substring(0, 6), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		stockPersistence.save(Stock.create(product.getId(), 0));

		Order order = directOrder(memberId, line(product.getId(), 1, UNIT_PRICE));
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);

		Payment payment = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
			"PK-contention-" + suffix, "idem-contention-" + suffix, UNIT_PRICE);
		payment.markInProgress("pg-payment-contention-" + suffix, LocalDateTime.now());
		payment.succeed(approvalOf(payment, UNIT_PRICE, "pg-tx-contention-" + suffix));
		Payment savedPayment = paymentPersistence.save(payment);

		return new PaidOrder(savedOrder.getId(), savedOrder.getOrderItems().get(0).getId(),
			savedPayment.getId(), product.getId());
	}

	private record PaidOrder(Long orderId, Long orderItemId, Long paymentId, Long productId) {
	}

	private record Outcome(OrderCancelResult result, Throwable failure) {
	}
}
