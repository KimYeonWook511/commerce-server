package com.commerce.order.application.service.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 만료 반영이 같은 주문을 정리하는 다른 흐름과 겹칠 때 지켜야 하는 것을 실제 DB 위에서 확인한다. 만료 반영은
 * 주문 행을 먼저 잠그므로, 주문 행을 잠그는 흐름(만료, 승인 직전 쓰기, 승인 확정)과 겹치면 먼저 잠근 쪽이 이기고
 * 기다린 쪽은 그 커밋을 보고 판정한다. 주문 행을 잠그지 않는 결제 시작과 겹치거나, 잠그기 전에 주문을 읽어 둔
 * 트랜잭션 안에서 불리면 결제·주문 행 버전에서 진다. 리포지토리나 outbox를 대역으로 바꾸면 그 경합의 무대 자체가
 * 사라져 이것을 확인할 수 없다.
 *
 * <p>상대 흐름이 먼저 커밋하는 순서는 이 시험이 잡는다. 반영을 정한 자리에 세워 두고 그 사이 상대를 커밋시킬 뿐,
 * 읽는 값과 저장 결과는 진짜 리포지토리와 진짜 잠금이 정한다. 진 반영이 내는 예외 타입도 확인한다 — 배치가 그
 * 타입에 재시도를 걸어 두었으므로 다른 예외로 바뀌면 재시도 대신 건너뛰기가 걸린다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	OrderPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class ExpireOrderServiceConcurrencyTest {

	private static final int THREADS = 2;
	private static final long MEMBER_ID = 1L;

	/** 순서를 강제할 만료 반영을 이 이름의 스레드로 돌려, 대역이 그 반영만 세워 두게 한다 */
	private static final String PAUSED_EXPIRATION = "expire-order-paused-expiration";

	private static final long WAIT_SECONDS = 10;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private PaymentApprovalService paymentApprovalService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	/** 만료 반영이 주문을 읽는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private OrderRepository orderRepository;

	/** 만료 반영이 결제를 읽거나 저장하는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(paymentPersistence, orderPersistence, outboxPersistence);
	}

	@DisplayName("같은 주문에 만료 처리가 동시에 들어오면 뒤에 잠근 쪽이 취소를 보고 멈춰, 한 번만 취소되고 재고 복구 outbox 이벤트도 하나만 남는다")
	@Test
	void expireOrder_whenConcurrentRequests_convergesToOneCancellation() throws Exception {
		// given
		Order saved = saveOrder();
		LocalDateTime requestedAt = pastDeadline();

		// when
		ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
		runConcurrent(() -> expireOrderService.expireOrder(saved.getId(), requestedAt), errors);

		// then
		assertThat(orderPersistence.getOrderStatusById(saved.getId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(outboxPersistence.count()).isEqualTo(1L);
		assertThat(errors).isEmpty();
	}

	// ── 반영이 주문 행을 잠그기 전에 주문 행을 잠그는 상대가 먼저 커밋한다 ──

	@DisplayName("만료 반영이 주문 행을 잠그기 전에 승인 직전 쓰기가 먼저 커밋되면 잠근 뒤 확인 중인 결제를 보고 만료하지 않으며 승인이 이어진다")
	@Test
	void expireOrder_whenApprovalCallCommitsBeforeLock_doesNotExpire() throws InterruptedException {
		// given
		Order order = saveOrder();
		Payment payment = saveReadyPayment(order);
		Expiration expiration = expireWhilePausedAfter(pauseBeforeOrderLock(), order, () ->
			paymentService.markInProgress(payment.getId(), "pg-payment-" + payment.getId(), LocalDateTime.now()));

		// then
		expiration.assertStoppedWithoutExpiring();
		assertNotExpired(order);
		assertThat(paymentStatus(payment)).isEqualTo(PaymentStatus.IN_PROGRESS);

		// 다시 판정해도 승인을 부른 뒤의 결제라 만료하지 않고, 승인은 그대로 이어져 확정된다.
		expireOrderService.expireOrder(order.getId(), pastDeadline());
		assertNotExpired(order);
		paymentApprovalService.complete(payment.getId(), order.getId(), approvalOf(payment, payment.getAmount(), "pg-tx-1"));
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.PAID);
		assertThat(paymentStatus(payment)).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	// ── 반영이 결제를 읽은 뒤 주문 행을 잠그지 않는 상대가 그 결제 행을 바꿔 먼저 커밋한다 ──

	@DisplayName("만료 반영이 결제를 읽은 뒤 결제 시작이 그 결제를 대체하면 결제 행 버전에서 지고, 다시 판정한 반영이 새 결제를 종결한다")
	@Test
	void expireOrder_whenPaymentRestartedAfterRead_closesNewPaymentOnRejudge() throws InterruptedException {
		// given
		Order order = saveOrder();
		Payment previous = saveReadyPayment(order);
		AtomicReference<Payment> restarted = new AtomicReference<>();
		Expiration expiration = expireWhilePausedAfter(pauseAfterPaymentRead(), order, () ->
			restarted.set(paymentService.start(order.getId(), MEMBER_ID, PaymentPg.TOSSPAYMENTS,
				"idem-restart-" + (++uniqueSuffix), order.getTotalPrice())));

		// then
		expiration.assertLostOptimisticLock();
		assertNotExpired(order);
		Payment superseded = reload(previous);
		assertThat(superseded.getCloseCode()).isEqualTo(PaymentCloseCode.SUPERSEDED);
		assertThat(paymentStatus(restarted.get())).isEqualTo(PaymentStatus.READY);

		// 다시 판정한 반영은 새 결제를 읽어 함께 종결한다.
		expireOrderService.expireOrder(order.getId(), pastDeadline());
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(outboxPersistence.count()).isEqualTo(1L);
		Payment closed = reload(restarted.get());
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		assertThat(paymentPersistence.findActiveByOrderId(order.getId())).isEmpty();
	}

	@DisplayName("만료 반영이 주문 행을 잠그기 전에 그 결제의 승인이 확정되면 잠근 뒤 결제 완료를 보고 만료하지 않는다")
	@Test
	void expireOrder_whenApprovalConfirmedBeforeLock_doesNotExpire() throws InterruptedException {
		// given
		Order order = saveOrder();
		Payment payment = saveReadyPayment(order);
		Expiration expiration = expireWhilePausedAfter(pauseBeforeOrderLock(), order, () -> {
			paymentService.markInProgress(payment.getId(), "pg-payment-" + payment.getId(), LocalDateTime.now());
			paymentApprovalService.complete(payment.getId(), order.getId(), approvalOf(payment, payment.getAmount(), "pg-tx-1"));
		});

		// then
		expiration.assertStoppedWithoutExpiring();
		assertPaidAndNotExpired(order, payment);

		// 다시 불러도 결제 완료라 오류 없이 멈춘다.
		expireOrderService.expireOrder(order.getId(), pastDeadline());
		assertPaidAndNotExpired(order, payment);
	}

	@DisplayName("만료 반영이 주문 행을 잠그기 전에 승인 직전 쓰기와 거절이 먼저 커밋되면 잠근 뒤 활성 결제가 없음을 보고 주문을 만료시킨다")
	@Test
	void expireOrder_whenPaymentDeclinedBeforeLock_expiresWithDeclinedPayment() throws InterruptedException {
		// given
		Order order = saveOrder();
		Payment payment = saveReadyPayment(order);
		Expiration expiration = expireWhilePausedAfter(pauseBeforeOrderLock(), order, () -> {
			paymentService.markInProgress(payment.getId(), "pg-payment-" + payment.getId(), LocalDateTime.now());
			paymentService.decline(payment.getId(), "거절");
		});

		// then
		expiration.assertExpired();
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(outboxPersistence.count()).isEqualTo(1L);
		// 결제 행에는 상대가 쓴 종결만 남고 반영은 그 결제를 건드리지 않는다.
		assertThat(reload(payment).getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
	}

	// ── 잠그기 전에 주문을 읽어 둔 트랜잭션에서 상대가 주문 행을 바꿔 먼저 커밋한다 ──

	@DisplayName("잠그기 전에 주문을 읽어 둔 트랜잭션의 만료 반영은 그사이 주문 행이 바뀌면 지고, 결제 종결도 함께 되돌아가 결제가 승인 전으로 남는다")
	@Test
	void expireOrder_whenOrderReadBeforeLockAndChanged_rollsBackPaymentClosure() throws InterruptedException {
		// given
		Order order = saveOrder();
		Payment payment = saveReadyPayment(order);
		Expiration expiration = expireInTransactionWhileOrderReadBeforeLock(order, () ->
			orderPersistence.incrementVersion(order.getId()));

		// then
		expiration.assertLostOptimisticLock();
		assertNotExpired(order);
		Payment result = reload(payment);
		assertThat(result.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(result.getCloseCode()).isNull();
		assertThat(result.getActiveOrderKey()).isEqualTo(order.getId());
	}

	// ── 반영이 주문 행을 잠그기 전에 새 결제가 생겨 승인까지 확정된다 ──

	@DisplayName("만료 반영이 주문 행을 잠그기 전에 새로 생긴 결제의 승인이 먼저 확정되면 잠근 뒤 결제 완료를 보고 만료하지 않는다")
	@Test
	void expireOrder_whenNewPaymentApprovedBeforeLock_doesNotExpire() throws InterruptedException {
		// given
		Order order = saveOrder();
		AtomicReference<Payment> approved = new AtomicReference<>();
		Expiration expiration = expireWhilePausedAfter(pauseBeforeOrderLock(), order, () -> {
			Payment started = paymentService.start(order.getId(), MEMBER_ID, PaymentPg.TOSSPAYMENTS,
				"idem-late-" + (++uniqueSuffix), order.getTotalPrice());
			paymentService.markInProgress(started.getId(), "pg-payment-" + started.getId(), LocalDateTime.now());
			paymentApprovalService.complete(started.getId(), order.getId(), approvalOf(started, started.getAmount(), "pg-tx-1"));
			approved.set(started);
		});

		// then
		expiration.assertStoppedWithoutExpiring();
		assertPaidAndNotExpired(order, approved.get());

		// 다시 불러도 결제 완료라 오류 없이 멈춘다.
		expireOrderService.expireOrder(order.getId(), pastDeadline());
		assertPaidAndNotExpired(order, approved.get());
	}

	// ── 순서 통제 ──

	/** 만료 반영이 주문 행을 잠그기 직전에 세운다. 상대가 그 잠금을 기다리지 않고 커밋할 수 있다 */
	private Pause pauseBeforeOrderLock() {
		Pause pause = new Pause();
		willAnswer(pause::waitThenCallReal).given(orderRepository).findByIdForUpdate(any());
		return pause;
	}

	/** 만료 반영이 결제를 읽은 자리에 세운다. 결제 시작도 같은 조회를 부르지만 반영 스레드만 선다 */
	private Pause pauseAfterPaymentRead() {
		Pause pause = new Pause();
		willAnswer(pause::callRealThenWait).given(paymentRepository).findActiveByOrderId(any());
		return pause;
	}


	/**
	 * 만료 반영을 세워 둔 채 상대를 커밋시키고, 반영을 마저 진행시킨다. 상대가 끝난 뒤에야 반영이 이어지므로
	 * 커밋 순서가 늘 상대 먼저다.
	 */
	private Expiration expireWhilePausedAfter(Pause pause, Order order, Runnable counterpart)
		throws InterruptedException {
		Expiration expiration = new Expiration();
		Thread thread = new Thread(() -> {
			try {
				expiration.expired.set(expireOrderService.expireOrder(order.getId(), pastDeadline()));
			} catch (Throwable ex) {
				expiration.thrown.set(ex);
			}
		}, PAUSED_EXPIRATION);
		thread.start();

		assertThat(pause.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		counterpart.run();
		pause.resume.countDown();
		thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		expiration.paused.set(pause.resumedBySignal.get());
		return expiration;
	}

	/**
	 * 만료 배치의 청크처럼 주문을 잠금 없이 먼저 읽은 트랜잭션 안에서 만료 반영을 부른다. 읽은 뒤 상대를 커밋시키고
	 * 반영을 이어 간다.
	 */
	private Expiration expireInTransactionWhileOrderReadBeforeLock(Order order, Runnable counterpart)
		throws InterruptedException {
		Expiration expiration = new Expiration();
		CountDownLatch read = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		Thread thread = new Thread(() -> {
			try {
				transactionTemplate.executeWithoutResult(status -> {
					orderRepository.findById(order.getId()).orElseThrow();
					read.countDown();
					try {
						expiration.paused.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
					}
					expiration.expired.set(expireOrderService.expireOrder(order.getId(), pastDeadline()));
				});
			} catch (Throwable ex) {
				expiration.thrown.set(ex);
			}
		});
		thread.start();

		assertThat(read.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		counterpart.run();
		resume.countDown();
		thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		return expiration;
	}

	private static boolean isPausedExpiration() {
		return PAUSED_EXPIRATION.equals(Thread.currentThread().getName());
	}

	private static final class Pause {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch resume = new CountDownLatch(1);
		/** 창이 실제로 열렸는지. 세워 둔 반영이 신호를 못 받고 그냥 지나가면 경합이 서지 않는다 */
		private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);

		private Object waitThenCallReal(InvocationOnMock invocation) throws Throwable {
			if (isPausedExpiration() && reached.getCount() > 0) {
				reached.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return invocation.callRealMethod();
		}

		private Object callRealThenWait(InvocationOnMock invocation) throws Throwable {
			Object result = invocation.callRealMethod();
			if (isPausedExpiration() && reached.getCount() > 0) {
				reached.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		}
	}

	private static final class Expiration {

		private final AtomicReference<Throwable> thrown = new AtomicReference<>();
		private final AtomicReference<Boolean> expired = new AtomicReference<>();
		private final AtomicBoolean paused = new AtomicBoolean(false);

		private void assertLostOptimisticLock() {
			assertThat(paused).isTrue();
			assertThat(thrown.get()).isInstanceOf(OptimisticLockingFailureException.class);
		}

		/** 잠근 뒤 앞선 커밋을 보고 오류 없이 바꾸지 않고 멈췄다 */
		private void assertStoppedWithoutExpiring() {
			assertThat(paused).isTrue();
			assertThat(thrown.get()).isNull();
			assertThat(expired.get()).isFalse();
		}

		private void assertExpired() {
			assertThat(paused).isTrue();
			assertThat(thrown.get()).isNull();
			assertThat(expired.get()).isTrue();
		}
	}

	// ── 헬퍼 ──

	/** 지금까지 만든 주문이 모두 만료 시점을 지난 시각 */
	private LocalDateTime pastDeadline() {
		return orderPaymentDeadline.expiresAt(LocalDateTime.now());
	}

	private void assertNotExpired(Order order) {
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		assertThat(outboxPersistence.count()).isZero();
	}

	private void assertPaidAndNotExpired(Order order, Payment payment) {
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.PAID);
		assertThat(paymentStatus(payment)).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(outboxPersistence.count()).isZero();
	}

	private Order saveOrder() {
		Order order = directOrder(MEMBER_ID, line(10L, 2, 1000));
		return orderPersistence.saveAndFlush(order);
	}

	private Payment saveReadyPayment(Order order) {
		int suffix = ++uniqueSuffix;
		return paymentPersistence.save(Payment.start(order.getId(), MEMBER_ID, PaymentPg.TOSSPAYMENTS,
			"PK-expire-" + suffix, "IDEM-expire-" + suffix, order.getTotalPrice()));
	}

	private Payment reload(Payment payment) {
		return paymentPersistence.findById(payment.getId()).orElseThrow();
	}

	private PaymentStatus paymentStatus(Payment payment) {
		return reload(payment).getStatus();
	}

	private void runConcurrent(Runnable task, ConcurrentLinkedQueue<Throwable> errors) throws InterruptedException {
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);
		CountDownLatch readyLatch = new CountDownLatch(THREADS);
		CountDownLatch startLatch = new CountDownLatch(1);
		CountDownLatch doneLatch = new CountDownLatch(THREADS);

		try {
			for (int i = 0; i < THREADS; i++) {
				executor.submit(() -> {
					readyLatch.countDown();
					try {
						startLatch.await();
						task.run();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					} catch (Throwable t) {
						errors.add(t);
					} finally {
						doneLatch.countDown();
					}
				});
			}

			readyLatch.await();
			startLatch.countDown();
			boolean completed = doneLatch.await(20, TimeUnit.SECONDS);
			assertThat(completed).isTrue();
		} finally {
			executor.shutdown();
			boolean terminated = executor.awaitTermination(5, TimeUnit.SECONDS);
			if (!terminated) {
				executor.shutdownNow();
			}
		}
	}
}
