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

import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.RecheckReviewedRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;
import com.commerce.payment.application.usecase.SendRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 1시간 넘기기와 넘긴 뒤 조회가 다른 흐름과 겹쳐도 결제사 호출이 늘지 않고 옛 근거로 상태를 바꾸지 않는지 실제 DB 위에서
 * 본다. 테스트용 결제사가 앞 호출을 붙잡아 두 흐름이 실제로 겹친 상태를 만든다.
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
class RefundHandOverConcurrencyTest {

	private static final int APPROVED_AMOUNT = 30_000;
	private static final int REFUND_AMOUNT = 10_000;
	private static final long WAIT_SECONDS = 10;
	private static final Duration PAST_HAND_OVER = Duration.ofHours(1).plusSeconds(1);

	@Autowired
	private SendRefundUseCase sendRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

	@Autowired
	private RecheckReviewedRefundUseCase recheckReviewedRefundUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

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

	@DisplayName("환불 대사가 1시간 직전에 집고 조회를 기다리는 사이 1시간 넘기기가 넘기면, 대사는 깨어나도 다시 보내지도 바꾸지도 않는다")
	@Test
	void handOver_whileReconcileWaitsForLookup_reconcileNeitherSendsNorChanges() throws Exception {
		Fixture fixture = unknownRefund();
		CountDownLatch lookupHeld = new CountDownLatch(1);
		pg.answerRefundLookup(pgPaymentKey -> {
			lookupHeld.countDown();
			awaitQuietly(releaseLookup);
			// 이 환불의 취소가 없다는 답이라, 넘기지 않았다면 같은 키로 다시 보냈을 것이다.
			return new PgRefundLookupResult(PgRefundLookup.none(APPROVED_AMOUNT), null, false, false);
		});
		moveClockTo(Duration.ofMinutes(59).plusSeconds(50));
		Future<?> reconcile = executor.submit(() -> reconcileRefundUseCase.reconcile());
		assertThat(lookupHeld.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		moveClockTo(PAST_HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		releaseLookup.countDown();
		reconcile.get(WAIT_SECONDS, TimeUnit.SECONDS);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("55분 직전에 보낸 취소의 답이 넘기기 뒤에 오면 반영하지 않고, 그 취소가 성립했으면 넘긴 뒤 조회가 찾아 완료한다")
	@Test
	void lateCancelAnswer_afterHandOver_isIgnoredThenFoundByRecheck() throws Exception {
		Fixture fixture = readyRefund();
		moveClockTo(Duration.ofMinutes(54).plusSeconds(50));
		pg.holdCancel();
		Future<?> dispatch = executor.submit(() -> dispatchRefundUseCase.dispatch());
		assertThat(pg.awaitCancelHeld()).isTrue();

		moveClockTo(PAST_HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		pg.releaseCancel();
		dispatch.get(WAIT_SECONDS, TimeUnit.SECONDS);

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);

		moveClockTo(Duration.ofMinutes(65));
		recheckReviewedRefundUseCase.recheck();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("두 서버의 넘긴 뒤 조회가 같은 환불을 동시에 다뤄도 조회는 한 번이고 돌려준 금액은 한 번만 오른다")
	@Test
	void twoRechecks_atOnce_lookUpOnceAndConfirmOnce() throws Exception {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.processThenLoseAnswer());
		sendRefundUseCase.sendNow(fixture.refundId(), reload(fixture).basis());
		moveClockTo(PAST_HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		moveClockTo(PAST_HAND_OVER.plusMinutes(10));
		CyclicBarrier start = new CyclicBarrier(2);

		Future<?> first = executor.submit(() -> {
			start.await();
			recheckReviewedRefundUseCase.recheck();
			return null;
		});
		Future<?> second = executor.submit(() -> {
			start.await();
			recheckReviewedRefundUseCase.recheck();
			return null;
		});
		first.get(WAIT_SECONDS, TimeUnit.SECONDS);
		second.get(WAIT_SECONDS, TimeUnit.SECONDS);

		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
	}

	// ── 헬퍼 ──

	/** 시계를 환불을 연 뒤 그만큼 지난 때로 옮긴다. 환불은 테스트가 시작될 때 열린다 */
	private void moveClockTo(Duration sinceOpened) {
		clockOffset.set(sinceOpened);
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
		String pgPaymentKey = "pg-hand-over-race-" + suffix;
		Payment payment = Payment.start(4_000L + suffix, 4_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-hand-over-race-" + suffix, "idem-hand-over-race-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-hand-over-race-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "hand-over-race-" + suffix);
		paymentPersistence.save(saved);
		return new Fixture(saved.getId(), refundPersistence.save(refund).getId(), pgPaymentKey);
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private record Fixture(Long paymentId, Long refundId, String pgPaymentKey) {
	}
}
