package com.commerce.order.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.domain.Order;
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
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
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
 * 승인 확정과 회원의 취소 요청이 같은 주문 행을 두고 겹칠 때를 실제 DB 위에서 확인한다. 두 흐름 모두
 * 주문 행을 잠근 뒤에야 자기 판정을 하므로, 어느 쪽이 먼저 잠그느냐로 결말이 갈린다.
 *
 * <p>어느 쪽이 이기는지는 시험마다 강제한다. 실제 운영에서 어느 쪽이 먼저 잠그는지는 타이밍에 달려 있어
 * 단언하지 않는다.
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
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class CancelOrderUseCaseSettlementConcurrencyTest {

	private static final int UNIT_PRICE = 10_000;
	private static final long WAIT_SECONDS = 10;

	/** 순서를 강제할 참여자를 이 이름으로 돌려, 대역이 그 참여자만 세워 두게 한다 */
	private static final String PAUSED_PARTICIPANT = "settlement-race-paused-participant";

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	/** 주문 행을 잠그는 시점을 잡으려고 감싼다. 잠그는 값과 그 뒤 판정은 진짜 리포지토리와 진짜 도메인이 정한다 */
	@MockitoSpyBean
	private OrderRepository orderRepository;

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
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, memberPersistence,
			productPersistence, orderPersistence, outboxPersistence, stockPersistence
		);
	}

	@DisplayName("취소가 주문 행을 먼저 잠그면 거부되고, 뒤이은 승인 확정은 결제완료로 끝나 환불이 생기지 않는다")
	@Test
	void cancelAndApprove_whenCancelLocksOrderFirst_rejectsCancelAndSettlesWithoutRefund()
		throws InterruptedException {
		Fixture fixture = readyAttempt();

		AtomicBoolean paused = new AtomicBoolean(true);
		CountDownLatch resume = new CountDownLatch(1);
		CountDownLatch orderLocked = pauseParticipantAfterOrderLocked(resume, paused, 1);

		AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
		Thread cancelling = startPausedParticipant(cancelFailure, () -> cancel(fixture));
		assertThat(orderLocked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		AtomicReference<PaymentView> approved = new AtomicReference<>();
		AtomicReference<Throwable> approveFailure = new AtomicReference<>();
		Thread approving = startThread("settlement-participant", approveFailure, () -> approved.set(approve(fixture)));
		resume.countDown();
		cancelling.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		approving.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		// 순서가 서지 않으면 아래 단언이 순차 실행도 통과시키므로 창이 실제로 열렸는지를 먼저 본다.
		assertThat(paused).isTrue();
		assertThat(cancelFailure.get()).isInstanceOf(OrderException.class);
		assertThat(((OrderException)cancelFailure.get()).getErrorCode())
			.isEqualTo(OrderErrorCode.ORDER_NOT_CANCELLABLE);
		assertThat(approveFailure.get()).isNull();
		assertThat(approved.get().status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.PAID);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	@DisplayName("승인이 주문 행을 먼저 잠그면 결제완료로 확정되고, 뒤이은 취소는 결제완료 취소 경로로 주문 취소 사유 환불을 연다")
	@Test
	void cancelAndApprove_whenApprovalLocksOrderFirst_settlesThenCancelsThroughPaidOrderPath()
		throws InterruptedException {
		Fixture fixture = readyAttempt();

		AtomicBoolean paused = new AtomicBoolean(true);
		CountDownLatch resume = new CountDownLatch(1);
		// 승인은 승인 직전 쓰기와 승인 확정에서 주문 행을 잠근다. 승인 확정의 잠금에 세운다.
		CountDownLatch orderLocked = pauseParticipantAfterOrderLocked(resume, paused, 2);

		AtomicReference<PaymentView> approved = new AtomicReference<>();
		AtomicReference<Throwable> approveFailure = new AtomicReference<>();
		Thread approving = startPausedParticipant(approveFailure, () -> approved.set(approve(fixture)));
		assertThat(orderLocked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		AtomicReference<OrderCancelResult> canceled = new AtomicReference<>();
		AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
		Thread cancelling = startThread("cancel-participant", cancelFailure, () -> canceled.set(cancel(fixture)));
		resume.countDown();
		approving.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		cancelling.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		assertThat(paused).isTrue();
		assertThat(approveFailure.get()).isNull();
		assertThat(approved.get().status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(cancelFailure.get()).isNull();
		assertThat(canceled.get().getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);

		List<Refund> refunds = refundPersistence.findAll();
		assertThat(refunds).hasSize(1);
		assertThat(refunds.get(0).getReason()).isEqualTo(RefundReason.ORDER_CANCELED);
	}

	// ── 순서 통제 ──

	/**
	 * 세워 둔 참여자가 주문 행을 잠근 자리에 세운다. 상대가 자기 트랜잭션을 마칠 때까지 그 잠금을 쥔 채
	 * 기다리게 되어, 상대의 같은 행 잠금 시도가 진짜 DB 락 대기로 막힌다.
	 *
	 * @param resume 세워 둔 참여자를 풀어 주는 신호
	 * @param paused 창이 실제로 열렸는지. 세워 둔 참여자가 신호를 못 받고 그냥 지나가면 경합이 서지 않는데,
	 *               그때도 단언이 순차 실행을 통과시키므로 부르는 쪽이 이 값을 함께 확인한다
	 * @param nthLock 세워 둔 참여자가 몇 번째로 주문 행을 잠근 자리에 설지
	 * @return 세워 둔 참여자가 주문 행을 잠그고 멈춰 섰음을 알리는 신호
	 */
	private CountDownLatch pauseParticipantAfterOrderLocked(CountDownLatch resume, AtomicBoolean paused, int nthLock) {
		CountDownLatch reachedPause = new CountDownLatch(1);
		AtomicInteger locks = new AtomicInteger();
		Answer<Object> lockThenPause = invocation -> {
			Object loaded = invocation.callRealMethod();
			if (isPausedParticipant() && locks.incrementAndGet() == nthLock) {
				reachedPause.countDown();
				paused.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return loaded;
		};
		willAnswer(lockThenPause).given(orderRepository).findByIdForUpdate(any());
		willAnswer(lockThenPause).given(orderRepository).findByIdAndMemberIdForUpdate(any(), any());
		return reachedPause;
	}

	private boolean isPausedParticipant() {
		return PAUSED_PARTICIPANT.equals(Thread.currentThread().getName());
	}

	private Thread startPausedParticipant(AtomicReference<Throwable> thrown, Runnable participant) {
		return startThread(PAUSED_PARTICIPANT, thrown, participant);
	}

	private Thread startThread(String name, AtomicReference<Throwable> thrown, Runnable participant) {
		Thread thread = new Thread(() -> {
			try {
				participant.run();
			} catch (Throwable ex) {
				thrown.set(ex);
			}
		}, name);
		thread.start();
		return thread;
	}

	// ── 헬퍼 ──

	private PaymentView approve(Fixture fixture) {
		return approvePaymentUseCase.approve(fixture.memberId(), fixture.paymentNumber(),
			"pg-key-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE);
	}

	private OrderCancelResult cancel(Fixture fixture) {
		return cancelOrderUseCase.cancel(fixture.memberId(), fixture.orderId(), "member-cancel-key", List.of());
	}

	private Fixture readyAttempt() {
		int suffix = uniqueSuffix.incrementAndGet();
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("settlement-race-" + suffix + "@example.com"), "password123", MemberUsername.from("race-" + suffix)));
		Product product = productPersistence.save(
			Product.create("상품-" + suffix, UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);
		stockPersistence.save(Stock.create(product.getId(), 0));

		PaymentView started = startPaymentUseCase.start(new StartPaymentCommand(
			member.getId(), saved.getId(), PaymentPg.TOSSPAYMENTS, "idem-settlement-" + suffix));
		return new Fixture(member.getId(), saved.getId(), started.paymentNumber());
	}

	private record Fixture(Long memberId, Long orderId, String paymentNumber) {
	}
}
