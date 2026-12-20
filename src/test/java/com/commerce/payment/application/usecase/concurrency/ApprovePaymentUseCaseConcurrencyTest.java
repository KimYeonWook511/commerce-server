package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.undetermined;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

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

import com.commerce.common.exception.CustomException;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.domain.OrderPaymentDeadline;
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
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.GetPaymentUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.PaymentPg;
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
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 승인 요청이 같은 시도의 다른 승인 요청, 같은 주문의 새 결제 시작, 주문 만료와 겹칠 때 하나만 이기고 진 쪽은
 * 이긴 쪽이 커밋한 상태로 다시 판정하는지 본다. 진 쪽이 이긴 쪽 커밋 전에 읽는 순서는 진 쪽을 첫 쓰기 직전에
 * 세워 만든다.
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
	PgCallLogPersistenceTestSupport.class
})
class ApprovePaymentUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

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

	@MockitoBean
	private Clock clock;

	/** 진 쪽을 판정 뒤 첫 쓰기 직전이나 전이 직전에 세우려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	/** 승인 직전 쓰기가 주문 행을 잠그는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private OrderRepository orderRepository;

	@MockitoSpyBean
	private PaymentService paymentService;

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

	private FakePaymentGateway gateway;
	private FakePgCallGuard circuit;

	/** 비어 있으면 시계는 지금을 돌려준다 */
	private final AtomicReference<LocalDateTime> movedNow = new AtomicReference<>();

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		circuit = FakePgCallGuard.delegatedFrom(pgCallGuard);
		willAnswer(invocation -> {
			LocalDateTime moved = movedNow.get();
			return moved == null ? Instant.now() : moved.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		gateway.releaseApproval();
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, outboxPersistence
		);
	}

	// ── 같은 시도에 승인 요청 둘 ──────────────────────────────────

	@DisplayName("같은 시도의 승인 요청 둘에서 진 쪽이 이긴 쪽 커밋 전에 결제를 읽었어도 승인 호출은 한 번이고 진 쪽은 다시 판정해 완료를 받는다")
	@Test
	void approve_whenLoserReadsBeforeWinnerCommits_callsGatewayOnce() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBeforeOrderLock();

		Race race = race(gate, () -> approve(fixture, UNIT_PRICE), () -> approve(fixture, UNIT_PRICE));

		assertThat(((PaymentView)race.winnerResult()).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(race.loserResult(PaymentView.class).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("같은 시도의 승인 요청 둘 중 하나가 확인 중으로 바꾼 뒤 만료 시점이 지나 다른 하나가 그 쓰기에 닿으면, 늦은 요청은 다시 주문하라는 거부가 아니라 확인 중을 받고 승인 호출은 한 번이다")
	@Test
	void approve_whenDeadlinePassesAfterOtherMarkedInProgress_returnsPending() throws InterruptedException {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));
		LocalDateTime afterDeadline = orderPaymentDeadline.expiresAt(LocalDateTime.now());
		Gate gate = pauseLoserBeforeReadingMarkInProgressTime();

		Race race = race(gate, () -> {
			PaymentView winner = approve(fixture, UNIT_PRICE);
			movedNow.set(afterDeadline);
			return winner;
		}, () -> approve(fixture, UNIT_PRICE));

		then(paymentService).should().markInProgress(anyLong(), anyString(), eq(afterDeadline));
		assertThat(((PaymentView)race.winnerResult()).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(race.loserResult(PaymentView.class).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("같은 시도의 승인 요청 둘에서 이긴 쪽이 먼저 커밋하면 진 쪽은 결제사를 부르지 않고 완료를 받는다")
	@Test
	void approve_whenWinnerCommitsFirst_callsGatewayOnce() {
		Fixture fixture = readyAttempt();

		PaymentView winner = approve(fixture, UNIT_PRICE);
		PaymentView loser = approve(fixture, UNIT_PRICE);

		assertThat(winner.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(loser.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(gateway.approveCalls()).isEqualTo(1);
	}

	@DisplayName("한 주문에 결제 시작과 승인 요청을 동시에 여러 번 보내도 완료는 많아야 하나이고, 결제사가 승인한 나머지는 모두 받아들이지 않음과 그 승인 금액이다")
	@Test
	void approveAndStart_whenFlooded_completeAtMostOnce() throws InterruptedException {
		Fixture fixture = readyAttempt();
		int threads = 6;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
		ExecutorService executor = Executors.newFixedThreadPool(threads);
		for (int i = 0; i < threads; i++) {
			boolean restarts = i % 2 == 0;
			executor.submit(() -> {
				ready.countDown();
				try {
					go.await();
					String number = restarts ? start(fixture).paymentNumber() : fixture.paymentNumber();
					approvePaymentUseCase.approve(fixture.member().getId(), number, key(), UNIT_PRICE);
				} catch (CustomException ex) {
					// 거부는 계약의 답이다.
				} catch (Throwable ex) {
					unexpected.add(ex);
				}
			});
		}
		ready.await();
		go.countDown();
		executor.shutdown();
		assertThat(executor.awaitTermination(WAIT_SECONDS * 3, TimeUnit.SECONDS)).isTrue();

		assertThat(unexpected).isEmpty();
		List<PaymentView> attempts = paymentPersistence.findAll().stream()
			.filter(payment -> payment.getOrderId().equals(fixture.order().getId()))
			.map(payment -> get(fixture, payment.getPaymentNumber()))
			.toList();
		assertThat(attempts).noneMatch(view -> view.status() == VisibleState.Status.PENDING);
		List<String> succeeded = attempts.stream()
			.filter(view -> view.status() == VisibleState.Status.SUCCEEDED)
			.map(PaymentView::paymentNumber)
			.toList();
		assertThat(succeeded).hasSizeLessThanOrEqualTo(1);
		List<String> others = new ArrayList<>(gateway.approvedPaymentNumbers());
		others.removeAll(succeeded);
		assertThat(others).allSatisfy(number -> {
			PaymentView view = get(fixture, number);
			assertThat(view.status()).isEqualTo(VisibleState.Status.REJECTED);
			assertThat(view.refundAmount()).isEqualTo(UNIT_PRICE);
		});
	}

	// ── 승인 요청과 새 결제 시작 ─────────────────────────────────

	@DisplayName("승인 요청이 결제사 호출 직전 전이 전에 새 결제 시작의 중단이 커밋되면 결제사를 부르지 않고 끝난 결제라는 거부를 받는다")
	@Test
	void approve_whenRestartCommitsBeforeMarkInProgress_rejectsAsClosed() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBefore(Point.MARK_IN_PROGRESS);

		Race race = race(gate, () -> start(fixture), () -> approve(fixture, UNIT_PRICE));

		race.assertLoserRejected(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("승인 요청의 호출 직전 전이와 새 결제 시작의 중단이 커밋 전에 부딪히면 승인 요청은 결제사를 부르지 않고 끝난 결제라는 거부를 받는다")
	@Test
	void approve_whenRestartCollidesWithMarkInProgress_rejectsAsClosed() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserAtFirstWrite();

		Race race = race(gate, () -> start(fixture), () -> approve(fixture, UNIT_PRICE));

		race.assertLoserRejected(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("결제창 금액이 다른 승인 요청의 실패 전이 전에 새 결제 시작의 중단이 커밋되면 끝난 결제라는 거부를 받는다")
	@Test
	void approve_whenRestartCommitsBeforeFailBeforeCall_rejectsAsClosed() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBefore(Point.FAIL_BEFORE_CALL);

		Race race = race(gate, () -> start(fixture), () -> approve(fixture, UNIT_PRICE - 1));

		race.assertLoserRejected(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("결제창 금액이 다른 승인 요청의 실패 전이와 새 결제 시작의 중단이 커밋 전에 부딪히면 끝난 결제라는 거부를 받는다")
	@Test
	void approve_whenRestartCollidesWithFailBeforeCall_rejectsAsClosed() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserAtFirstWrite();

		Race race = race(gate, () -> start(fixture), () -> approve(fixture, UNIT_PRICE - 1));

		race.assertLoserRejected(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("승인 요청이 먼저 호출 직전 전이를 커밋하고 답을 기다리는 동안의 새 결제 시작은 결제 결과 확인 중이라는 거부를 받는다")
	@Test
	void start_whenApprovalAwaitingAnswer_rejectsAsPending() throws Exception {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));
		gateway.holdApproval();
		ExecutorService requester = Executors.newSingleThreadExecutor();
		var approving = requester.submit(() -> approve(fixture, UNIT_PRICE));
		assertThat(gateway.awaitApprovalHeld()).isTrue();

		Throwable rejected = catchThrowable(() -> start(fixture));
		gateway.releaseApproval();
		PaymentView approved = approving.get(WAIT_SECONDS, TimeUnit.SECONDS);
		requester.shutdown();

		assertRejected(rejected, PaymentErrorCode.PAYMENT_RESULT_PENDING);
		assertThat(approved.status()).isEqualTo(VisibleState.Status.PENDING);
	}

	@DisplayName("새 결제 시작이 판정을 마친 뒤 승인 요청이 호출 직전 전이를 커밋하면 결제 시작은 다시 판정해 결제 결과 확인 중이라는 거부를 받는다")
	@Test
	void start_whenApprovalCommitsAfterStartRead_rejectsAsPending() throws Exception {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));
		gateway.holdApproval();
		Gate gate = pauseLoserAtFirstWrite();
		ExecutorService requester = Executors.newSingleThreadExecutor();

		Race race = race(gate, () -> {
			var approving = requester.submit(() -> approve(fixture, UNIT_PRICE));
			awaitHeld();
			return approving;
		}, () -> start(fixture));
		gateway.releaseApproval();
		requester.shutdown();
		assertThat(requester.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		race.assertLoserRejected(PaymentErrorCode.PAYMENT_RESULT_PENDING);
		assertThat(gateway.approveCalls()).isEqualTo(1);
	}

	// ── 승인 요청과 주문 만료 ────────────────────────────────────

	@DisplayName("승인 요청이 판정을 통과한 뒤 호출 직전 전이 전에 주문 만료가 커밋되면 결제사를 부르지 않고 다시 주문해야 한다는 거부를 받는다")
	@Test
	void approve_whenExpiryCommitsBeforeMarkInProgress_rejectsAsNotPayable() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBefore(Point.MARK_IN_PROGRESS);

		Race race = race(gate, () -> expire(fixture), () -> approve(fixture, UNIT_PRICE));

		race.assertLoserRejected(PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("승인 요청의 호출 직전 전이가 결제를 읽고 주문 행을 잠그기 전에 주문 만료가 커밋되면, 잠근 뒤 취소를 보고 결제사를 부르지 않고 다시 주문해야 한다는 거부를 받는다")
	@Test
	void approve_whenExpiryCommitsBeforeMarkInProgressLocksOrder_rejectsAsNotPayable() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBeforeOrderLock();

		Race race = race(gate, () -> expire(fixture), () -> approve(fixture, UNIT_PRICE));

		race.assertLoserRejected(PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("결제창 금액이 다른 승인 요청의 실패 전이 전에 주문 만료가 커밋되면 다시 주문해야 한다는 거부를 받는다")
	@Test
	void approve_whenExpiryCommitsBeforeFailBeforeCall_rejectsAsNotPayable() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserBefore(Point.FAIL_BEFORE_CALL);

		Race race = race(gate, () -> expire(fixture), () -> approve(fixture, UNIT_PRICE - 1));

		race.assertLoserRejected(PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("결제창 금액이 다른 승인 요청의 실패 전이와 주문 만료가 커밋 전에 부딪히면 다시 주문해야 한다는 거부를 받는다")
	@Test
	void approve_whenExpiryCollidesWithFailBeforeCall_rejectsAsNotPayable() throws InterruptedException {
		Fixture fixture = readyAttempt();
		Gate gate = pauseLoserAtFirstWrite();

		Race race = race(gate, () -> expire(fixture), () -> approve(fixture, UNIT_PRICE - 1));

		race.assertLoserRejected(PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
	}

	// ── 순서 만들기 ──────────────────────────────────────────────

	private enum Point {
		MARK_IN_PROGRESS,
		FAIL_BEFORE_CALL
	}

	/** 진 쪽이 판정에 쓸 행을 다 읽고 첫 결제 쓰기 직전에 선다 */
	private Gate pauseLoserAtFirstWrite() {
		Gate gate = new Gate();
		willAnswer(gate::pause).given(paymentRepository).save(any());
		willAnswer(gate::pause).given(paymentRepository).saveChecked(any());
		return gate;
	}

	/**
	 * 진 쪽이 호출 직전 전이의 트랜잭션에서 결제를 읽고 주문 행을 잠그기 직전에 선다. 주문 행을 잠그는 이긴 쪽이
	 * 그 잠금을 기다리지 않고 커밋할 수 있다.
	 */
	private Gate pauseLoserBeforeOrderLock() {
		Gate gate = new Gate();
		willAnswer(gate::pause).given(orderRepository).findByIdForUpdate(any());
		return gate;
	}

	/** 진 쪽이 판정을 통과하고 그 전이의 트랜잭션에 들어가기 직전에 선다 */
	private Gate pauseLoserBefore(Point point) {
		Gate gate = new Gate();
		switch (point) {
			case MARK_IN_PROGRESS -> willAnswer(gate::pause).given(paymentService).markInProgress(anyLong(), anyString(), any());
			case FAIL_BEFORE_CALL -> willAnswer(gate::pause).given(paymentService).failBeforeCall(anyLong(), anyLong(), anyLong(), any());
		}
		return gate;
	}

	/** 진 쪽이 확인 중으로 바꾸는 쓰기에 넘길 시각을 읽기 전, 결제사 호출 허락을 받는 자리에 선다 */
	private Gate pauseLoserBeforeReadingMarkInProgressTime() {
		Gate gate = new Gate();
		willAnswer(invocation -> {
			gate.holdIfLoser();
			return circuit.tryAcquire();
		}).given(pgCallGuard).tryAcquire();
		return gate;
	}

	private Race race(Gate gate, Supplier<?> winnerCall, Supplier<?> loserCall) throws InterruptedException {
		AtomicReference<Object> loserResult = new AtomicReference<>();
		AtomicReference<Throwable> loserThrown = new AtomicReference<>();
		Thread loser = new Thread(() -> {
			try {
				loserResult.set(loserCall.get());
			} catch (Throwable ex) {
				loserThrown.set(ex);
			}
		});
		gate.loser = loser;
		loser.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		Object winnerResult = winnerCall.get();
		gate.release.countDown();
		loser.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		return new Race(winnerResult, loserResult.get(), loserThrown.get());
	}

	private void awaitHeld() {
		try {
			assertThat(gateway.awaitApprovalHeld()).isTrue();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	private static Throwable catchThrowable(Runnable call) {
		try {
			call.run();
			return null;
		} catch (Throwable ex) {
			return ex;
		}
	}

	private static void assertRejected(Throwable thrown, PaymentErrorCode expected) {
		assertThat(thrown).isInstanceOfSatisfying(PaymentException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private PaymentView approve(Fixture fixture, int amount) {
		return approvePaymentUseCase.approve(fixture.member().getId(), fixture.paymentNumber(), key(), amount);
	}

	private PaymentView start(Fixture fixture) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			fixture.member().getId(), fixture.order().getId(), PaymentPg.TOSSPAYMENTS, "idem-" + uniqueSuffix.incrementAndGet()));
	}

	/** 결제 기한이 지난 시각으로 만료를 반영한다 */
	private Void expire(Fixture fixture) {
		expireOrderService.expireOrder(fixture.order().getId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()));
		return null;
	}

	private PaymentView get(Fixture fixture, String paymentNumber) {
		return getPaymentUseCase.get(fixture.member().getId(), paymentNumber);
	}

	private static String key() {
		return "pg-key-" + uniqueSuffix.incrementAndGet();
	}

	private Fixture readyAttempt() {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("approve-race-" + uniqueSuffix.incrementAndGet() + "@example.com"), "password123", MemberUsername.from("race-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);
		Fixture fixture = new Fixture(member, saved, null);
		return new Fixture(member, saved, start(fixture).paymentNumber());
	}

	private record Fixture(Member member, Order order, String paymentNumber) {
	}

	/** 진 쪽 스레드가 처음 닿을 때만 선다. 이긴 쪽과 그 뒤의 다시 판정은 지나간다 */
	private static final class Gate {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private volatile Thread loser;

		private Object pause(InvocationOnMock invocation) throws Throwable {
			holdIfLoser();
			return invocation.callRealMethod();
		}

		private void holdIfLoser() throws InterruptedException {
			if (Thread.currentThread() == loser && reached.getCount() > 0) {
				reached.countDown();
				release.await(WAIT_SECONDS, TimeUnit.SECONDS);
			}
		}
	}

	private record Race(Object winnerResult, Object loserResult, Throwable loserThrown) {

		private <T> T loserResult(Class<T> type) {
			assertThat(loserThrown).isNull();
			return type.cast(loserResult);
		}

		private void assertLoserRejected(PaymentErrorCode expected) {
			assertRejected(loserThrown, expected);
		}
	}
}
