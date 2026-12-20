package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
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

import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;
import com.commerce.payment.application.usecase.SendRefundUseCase;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 같은 환불을 회원 요청 흐름과 발송 배치, 또는 두 서버의 환불 대사가 겹쳐 다뤄도 결제사 취소 호출이 한 번이고 옛
 * 근거로 상태를 바꾸지 않는지 실제 DB 위에서 본다. 테스트용 결제사가 앞 호출을 붙잡아 두 흐름이 실제로 겹친 상태를
 * 만든다.
 *
 * <p>시계는 실제 시각에 테스트가 옮긴 만큼을 더한다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class RefundBatchConcurrencyTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private SendRefundUseCase sendRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway pg;
	private ExecutorService executor;
	private final AtomicReference<Duration> clockOffset = new AtomicReference<>(Duration.ZERO);
	private final CountDownLatch releaseLookup = new CountDownLatch(1);

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		executor = Executors.newFixedThreadPool(2);
		clockOffset.set(Duration.ZERO);
		willAnswer(invocation -> Instant.now().plus(clockOffset.get())).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		pg.releaseCancel();
		releaseLookup.countDown();
		executor.shutdownNow();
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("발송 배치가 결제사 답을 기다리는 동안 회원 요청 흐름이 같은 환불을 보내려 하면 집지 못하고 결제사 호출은 한 번이다")
	@Test
	void memberFlow_whileDispatchWaitsForPg_doesNotCallAgain() throws Exception {
		Fixture fixture = readyRefund();
		Refund opened = reload(fixture);
		moveClock(Duration.ofSeconds(11));
		pg.holdCancel();
		Future<?> dispatch = executor.submit(() -> dispatchRefundUseCase.dispatch());
		assertThat(pg.awaitCancelHeld()).isTrue();

		SendOutcome memberOutcome = sendRefundUseCase.sendNow(fixture.refundId(), opened.basis());
		pg.releaseCancel();
		dispatch.get(WAIT_SECONDS, TimeUnit.SECONDS);

		assertThat(memberOutcome).isEqualTo(SendOutcome.NOT_CLAIMED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("회원 요청 흐름이 결제사 답을 기다리는 동안 발송 배치가 돌아도 그 환불을 보내지 않고 결제사 호출은 한 번이다")
	@Test
	void dispatch_whileMemberFlowWaitsForPg_doesNotCallAgain() throws Exception {
		Fixture fixture = readyRefund();
		Refund opened = reload(fixture);
		pg.holdCancel();
		Future<SendOutcome> member = executor.submit(() -> sendRefundUseCase.sendNow(fixture.refundId(), opened.basis()));
		assertThat(pg.awaitCancelHeld()).isTrue();

		moveClock(Duration.ofSeconds(11));
		dispatchRefundUseCase.dispatch();
		pg.releaseCancel();

		assertThat(member.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(SendOutcome.CALLED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("두 서버의 환불 대사가 같은 환불을 동시에 다뤄도 조회와 다시 보낸 취소는 한 번씩이다")
	@Test
	void twoReconciles_atOnce_callPgOnce() throws Exception {
		Fixture fixture = unknownRefund();
		moveClock(Duration.ofSeconds(11));
		CyclicBarrier start = new CyclicBarrier(2);

		Future<?> first = executor.submit(() -> {
			start.await();
			reconcileRefundUseCase.reconcile();
			return null;
		});
		Future<?> second = executor.submit(() -> {
			start.await();
			reconcileRefundUseCase.reconcile();
			return null;
		});
		first.get(WAIT_SECONDS, TimeUnit.SECONDS);
		second.get(WAIT_SECONDS, TimeUnit.SECONDS);

		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		// 처음 보낸 것과 대사가 다시 보낸 것 하나씩이다.
		assertThat(pg.cancelCalls()).isEqualTo(2);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("한 서버의 대사가 조회 뒤 멈춘 사이 다른 서버가 같은 환불을 다시 집으면, 깨어난 쪽은 옛 근거라 보내지도 바꾸지도 않는다")
	@Test
	void staleReconcile_afterOtherServerReclaimed_doesNotSendOrChange() throws Exception {
		Fixture fixture = unknownRefund();
		AtomicInteger lookups = new AtomicInteger();
		CountDownLatch firstLookupHeld = new CountDownLatch(1);
		pg.answerRefundLookup(pgPaymentKey -> {
			if (lookups.incrementAndGet() == 1) {
				// 먼저 집은 서버는 이 환불의 취소가 없다는 답을 받은 채 멈춘다.
				firstLookupHeld.countDown();
				awaitQuietly(releaseLookup);
				return new PgRefundLookupResult(PgRefundLookup.none(APPROVED_AMOUNT), null, false, false);
			}
			// 뒤에 집은 서버의 조회는 답을 받지 못해 결과를 모르는 채로 둔다.
			return new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true);
		});
		moveClock(Duration.ofSeconds(11));
		Future<?> stale = executor.submit(() -> reconcileRefundUseCase.reconcile());
		assertThat(firstLookupHeld.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		moveClock(Duration.ofSeconds(31));
		reconcileRefundUseCase.reconcile();
		Refund reclaimed = reload(fixture);
		releaseLookup.countDown();
		stale.get(WAIT_SECONDS, TimeUnit.SECONDS);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getReconcileCount()).isEqualTo(2);
		assertThat(refund.basis()).isEqualTo(reclaimed.basis());
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).isEmpty();
	}

	// ── 헬퍼 ──

	private void moveClock(Duration duration) {
		clockOffset.updateAndGet(offset -> offset.plus(duration));
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 결제사에 닿기 전에 끊긴 취소로 결과를 모르는 환불을 만든다. 결제사는 그 뒤 처리하는 답으로 돌아온다 */
	private Fixture unknownRefund() {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.lostBeforeArrival());
		sendRefundUseCase.sendNow(fixture.refundId(), reload(fixture).basis());
		pg.answerCancel(CancelReply.process());
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		return fixture;
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수한다 */
	private Fixture readyRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-batch-race-" + suffix;
		Payment payment = Payment.start(9_000L + suffix, 9_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-batch-race-" + suffix, "idem-batch-race-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-batch-race-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "batch-race-" + suffix);
		paymentPersistence.save(saved);
		return new Fixture(refundPersistence.save(refund).getId(), pgPaymentKey);
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private record Fixture(Long refundId, String pgPaymentKey) {
	}
}
