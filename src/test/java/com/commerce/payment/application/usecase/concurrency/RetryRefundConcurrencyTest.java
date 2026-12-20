package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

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

import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.RefundRetryResult;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.RetryRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 운영자 환불이 다른 운영자 환불·알림 배치·늦게 온 자동 취소 답과 겹쳐도 결제사 취소가 많아야 하나이고, 경합에 져도
 * 자기 집기에 막히지 않는지 실제 DB 위에서 본다.
 *
 * <p>겹친 상태는 테스트용 결제사가 앞 호출을 붙잡거나 테스트용 시계를 옮겨 만든다. 알린 시각 기록과의 경합은 운영자 환불의
 * 전이가 저장되기 직전에 다른 트랜잭션으로 알린 시각을 커밋해 만든다. 결제사 조회는 테스트용 결제사가 쌓은 취소 내역으로
 * 답한다. 시계는 실제 시각에 테스트가 옮긴 만큼을 더한다.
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
class RetryRefundConcurrencyTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final int THREADS = 8;
	private static final long WAIT_SECONDS = 10;
	private static final String REJECT_MESSAGE = "환불이 거절되었습니다.";
	/** 운영자 환불이 멈춘 것으로 보기까지의 시간보다 조금 긴 시간 */
	private static final Duration PAST_RETRY_STALE = Duration.ofSeconds(61);
	/** 결제사가 처리하지 않았다고 답한 뒤 새 키를 쓰기까지 기다리는 시간보다 조금 긴 시간 */
	private static final Duration PAST_SEND_GRACE = Duration.ofSeconds(91);
	private static final Duration PAST_HAND_OVER = Duration.ofHours(1).plusSeconds(1);
	/** 끼워 넣은 알림 쓰기가 다시 끼워 넣기를 부르지 않게 한다 */
	private static final ThreadLocal<Boolean> NOTIFYING = ThreadLocal.withInitial(() -> false);

	@Autowired
	private RetryRefundUseCase retryRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

	@Autowired
	private RefundService refundService;

	@MockitoSpyBean
	private RefundRepository refundRepository;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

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
	private final AtomicReference<NotifyBeforeSave> notifyBeforeRefundSave = new AtomicReference<>();
	private final AtomicReference<NotifyBeforeSave> notifyBeforePaymentSave = new AtomicReference<>();
	private final AtomicInteger interleavedNotifies = new AtomicInteger();
	private final CountDownLatch releaseHeld = new CountDownLatch(1);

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
		willAnswer(invocation -> {
			Refund refund = invocation.getArgument(0);
			notifyIfArmed(notifyBeforeRefundSave, refund, refund.getId());
			return invocation.callRealMethod();
		}).given(refundRepository).saveChecked(any());
		willAnswer(invocation -> {
			notifyIfArmed(notifyBeforePaymentSave, null, null);
			return invocation.callRealMethod();
		}).given(paymentRepository).saveChecked(any());
	}

	@AfterEach
	void tearDown() {
		notifyBeforeRefundSave.set(null);
		notifyBeforePaymentSave.set(null);
		interleavedNotifies.set(0);
		pg.releaseCancel();
		releaseHeld.countDown();
		executor.shutdownNow();
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	// ── 동시 요청 ──

	@DisplayName("한 환불에 운영자 환불을 동시에 여러 번 보내면 모두 답을 받고 결제사 취소는 하나이며 환불은 완료된다")
	@Test
	void retry_whenManyAtOnce_cancelsAtMostOnceAndAllAnswer() throws Exception {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);

		Outcomes outcomes = runConcurrently(() -> retryRefundUseCase.retry(fixture.refundId()));

		assertThat(outcomes.errors()).isEmpty();
		assertThat(outcomes.results()).hasSize(THREADS).allSatisfy(result -> {
			if (result.refundStatus() == RefundRetryResult.Status.PENDING) {
				assertThat(result.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			} else {
				assertThat(result.reviewReason()).isNull();
			}
		});
		assertThat(outcomes.results()).anyMatch(result -> result.refundStatus() == RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertRefundedOnce(fixture);
	}

	@DisplayName("운영자 환불이 결제사 취소를 기다리는 동안 온 운영자 환불들은 결제사를 부르지 않고 진행 중과 마지막 이유·환불 거절 사유를 받는다")
	@Test
	void retry_whileAnotherIsProcessing_answersPendingWithLastReasonWithoutPgCall() throws Exception {
		Fixture fixture = rejectedLongAgo();
		pg.holdCancel();
		Future<RefundRetryResult> first = executor.submit(() -> retryRefundUseCase.retry(fixture.refundId()));
		assertThat(pg.awaitCancelHeld()).isTrue();

		Outcomes during = runConcurrently(() -> retryRefundUseCase.retry(fixture.refundId()));

		assertThat(during.errors()).isEmpty();
		assertThat(during.results()).hasSize(THREADS).allSatisfy(result -> {
			assertThat(result.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
			assertThat(result.reviewReason()).isEqualTo(RefundReviewReason.PG_REJECTED);
			assertThat(result.rejectReason()).isEqualTo(REJECT_MESSAGE);
		});
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(1);

		pg.releaseCancel();
		assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertRefundedOnce(fixture);
	}

	@DisplayName("이미 완료된 환불에 운영자 환불을 동시에 보내면 모두 완료와 빈 이유·환불 거절 사유를 받고 결제사를 부르지 않는다")
	@Test
	void retry_whenAlreadySucceeded_answersSucceededWithoutPgCall() throws Exception {
		Fixture fixture = rejectedLongAgo();
		assertThat(retryRefundUseCase.retry(fixture.refundId()).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		int lookupCalls = pg.refundLookupCalls();
		Refund succeeded = reload(fixture);

		Outcomes outcomes = runConcurrently(() -> retryRefundUseCase.retry(fixture.refundId()));

		assertThat(outcomes.errors()).isEmpty();
		assertThat(outcomes.results()).hasSize(THREADS).allSatisfy(result -> {
			assertThat(result.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
			assertThat(result.reviewReason()).isNull();
			assertThat(result.rejectReason()).isNull();
		});
		assertThat(pg.refundLookupCalls()).isEqualTo(lookupCalls);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(reload(fixture).getVersion()).isEqualTo(succeeded.getVersion());
		assertRefundedOnce(fixture);
	}

	// ── 운영자 환불끼리 겹침 ──

	@DisplayName("앞 운영자 환불이 조회에서 멈추면 1분 안의 운영자 환불은 집지 못하고, 1분 뒤의 운영자 환불이 집어 완료하며, 늦게 깨어난 앞 요청은 보내기 직전 확인에서 물러난다")
	@Test
	void retry_whenEarlierWakesAfterStaleClaimTaken_backsOffAtSendCheck() throws Exception {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		AtomicBoolean holdFirstLookup = new AtomicBoolean(true);
		CountDownLatch lookupHeld = new CountDownLatch(1);
		pg.answerRefundLookup(pgPaymentKey -> {
			if (holdFirstLookup.getAndSet(false)) {
				lookupHeld.countDown();
				awaitQuietly(releaseHeld);
			}
			// 붙잡힌 동안 결제사에는 아무 취소도 없다.
			return new PgRefundLookupResult(PgRefundLookup.none(APPROVED_AMOUNT), null, false, false);
		});
		Future<RefundRetryResult> earlier = executor.submit(() -> retryRefundUseCase.retry(fixture.refundId()));
		assertThat(lookupHeld.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

		clockOffset.set(Duration.ofSeconds(30));
		RefundRetryResult busy = retryRefundUseCase.retry(fixture.refundId());

		assertThat(busy.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(busy.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);

		clockOffset.set(PAST_RETRY_STALE);
		RefundRetryResult later = retryRefundUseCase.retry(fixture.refundId());

		assertThat(later.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		releaseHeld.countDown();
		assertThat(earlier.get(WAIT_SECONDS, TimeUnit.SECONDS).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertRefundedOnce(fixture);
	}

	@DisplayName("보내기 직전 확인을 커밋한 앞 운영자 환불이 결제사에 닿기 전에 멈춘 사이 거절 답을 받아도, 다른 운영자 환불은 마지막 확인부터 90초 안에 새 키로 보내지 않아 늦게 닿은 옛 키의 취소 하나만 남는다")
	@Test
	void retry_whenEarlierSendsOldKeyLate_othersDoNotUseNewKeyWithinGrace() throws Exception {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		CountDownLatch cancelHeld = new CountDownLatch(1);
		pg.beforeNextCancel(() -> {
			cancelHeld.countDown();
			awaitQuietly(releaseHeld);
		});
		Future<RefundRetryResult> earlier = executor.submit(() -> retryRefundUseCase.retry(fixture.refundId()));
		assertThat(cancelHeld.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		String oldKey = reload(fixture).getRefundKey() + "-0";

		// 결제사 앞단이 처리하지도 남기지도 않고 문서에 있는 오류 코드로 막은 답. 새 키로 보낼 수 있는 답이다.
		pg.answerCancel(CancelReply.transientAnswer(FakePaymentGateway.cancelError("FAILED_INTERNAL_SYSTEM_PROCESSING",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false)));
		clockOffset.set(PAST_RETRY_STALE);
		RefundRetryResult rejected = retryRefundUseCase.retry(fixture.refundId());

		assertThat(rejected.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(reload(fixture).getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);

		pg.answerCancel(CancelReply.process());
		clockOffset.set(PAST_RETRY_STALE.plusSeconds(30));
		RefundRetryResult tooSoon = retryRefundUseCase.retry(fixture.refundId());

		assertThat(tooSoon.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(tooSoon.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(reload(fixture).getReviewCode()).isEqualTo(RefundReviewCode.RESEND_TOO_SOON);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey).containsOnly(oldKey);

		releaseHeld.countDown();
		assertThat(earlier.get(WAIT_SECONDS, TimeUnit.SECONDS).refundStatus())
			.isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(pgCancels(fixture)).hasSize(1);

		clockOffset.set(PAST_RETRY_STALE.plus(PAST_SEND_GRACE));
		RefundRetryResult done = retryRefundUseCase.retry(fixture.refundId());

		assertThat(done.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey).containsOnly(oldKey);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertRefundedOnce(fixture);
	}

	// ── 자동 취소 답과 겹침 ──

	@DisplayName("1시간 넘기기 직전에 보낸 자동 취소가 결제사에 머무는 동안 운영자 환불해도 새 취소가 성립하지 않고, 넘긴 뒤 온 자동 취소 답은 반영되지 않으며, 다음 운영자 환불이 조회로 완료한다")
	@Test
	void retry_whenLateAutoCancelAnswerOverlaps_neverAppliesOldBasisAndCancelsOnce() throws Exception {
		Fixture fixture = readyRefund();
		clockOffset.set(Duration.ofMinutes(54).plusSeconds(50));
		pg.holdCancel();
		Future<?> dispatch = executor.submit(() -> dispatchRefundUseCase.dispatch());
		assertThat(pg.awaitCancelHeld()).isTrue();
		clockOffset.set(PAST_HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);

		RefundRetryResult overlapped = retryRefundUseCase.retry(fixture.refundId());

		assertThat(overlapped.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(overlapped.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		Refund beforeLateAnswer = reload(fixture);

		pg.releaseCancel();
		dispatch.get(WAIT_SECONDS, TimeUnit.SECONDS);

		Refund afterLateAnswer = reload(fixture);
		assertThat(afterLateAnswer.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(afterLateAnswer.getVersion()).isEqualTo(beforeLateAnswer.getVersion());
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isZero();
		assertThat(pgCancels(fixture)).hasSize(1);

		RefundRetryResult done = retryRefundUseCase.retry(fixture.refundId());

		assertThat(done.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(2);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertRefundedOnce(fixture);
	}

	// ── 알린 시각 기록과 겹침 ──

	@DisplayName("운영자 환불의 집기가 알린 시각 기록과 겹쳐 지면 다시 집어 결제사를 조회하고 완료하며, 알린 시각도 남는다")
	@Test
	void retry_whenClaimLosesToNotifyWrite_claimsAgainAndCompletes() {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		notifyBeforeRefundSave.set(new NotifyBeforeSave(fixture.refundId(), RetryRefundConcurrencyTest::isClaim, 1));

		RefundRetryResult result = retryRefundUseCase.retry(fixture.refundId());

		assertThat(interleavedNotifies.get()).isEqualTo(1);
		assertThat(result.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(reload(fixture).getLastNotifyAt()).isNotNull();
		assertRefundedOnce(fixture);
	}

	@DisplayName("운영자 환불의 보내기 직전 확인이 알린 시각 기록과 겹쳐 지면 그 확인을 다시 해 결제사에 보내고 완료하며, 알린 시각도 남는다")
	@Test
	void retry_whenSendCheckLosesToNotifyWrite_checksAgainAndSends() {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		notifyBeforeRefundSave.set(
			new NotifyBeforeSave(fixture.refundId(), RetryRefundConcurrencyTest::isSendCheck, 1));

		RefundRetryResult result = retryRefundUseCase.retry(fixture.refundId());

		assertThat(interleavedNotifies.get()).isEqualTo(1);
		assertThat(result.refundStatus()).isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelRequests()).singleElement().extracting(PgCancelRequest::pgIdempotencyKey)
			.isEqualTo(reload(fixture).getRefundKey() + "-0");
		assertThat(reload(fixture).getLastNotifyAt()).isNotNull();
		assertRefundedOnce(fixture);
	}

	@DisplayName("운영자 환불의 집기가 알린 시각 기록에 끝내 지면 결제사를 부르지 않고 지금 상태로 답하고, 집기가 남지 않아 다음 운영자 환불이 바로 완료한다")
	@Test
	void retry_whenClaimKeepsLosing_answersCurrentStateWithoutHolding() {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		notifyBeforeRefundSave.set(
			new NotifyBeforeSave(fixture.refundId(), RetryRefundConcurrencyTest::isClaim, Integer.MAX_VALUE));

		RefundRetryResult lost = retryRefundUseCase.retry(fixture.refundId());

		assertThat(lost.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(lost.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(reload(fixture).getRetryStartedAt()).isNull();

		notifyBeforeRefundSave.set(null);
		assertThat(retryRefundUseCase.retry(fixture.refundId()).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertRefundedOnce(fixture);
	}

	@DisplayName("운영자 환불의 보내기 직전 확인이 알린 시각 기록에 끝내 지면 보내지 않고 집기를 놓아, 다음 운영자 환불이 1분을 기다리지 않고 완료한다")
	@Test
	void retry_whenSendCheckKeepsLosing_releasesClaimWithoutSending() {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		notifyBeforeRefundSave.set(
			new NotifyBeforeSave(fixture.refundId(), RetryRefundConcurrencyTest::isSendCheck, Integer.MAX_VALUE));

		RefundRetryResult lost = retryRefundUseCase.retry(fixture.refundId());

		assertThat(lost.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(lost.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(pg.cancelCalls()).isZero();
		assertThat(reload(fixture).getRetryStartedAt()).isNull();

		notifyBeforeRefundSave.set(null);
		assertThat(retryRefundUseCase.retry(fixture.refundId()).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertRefundedOnce(fixture);
	}

	@DisplayName("결제사 취소 성립의 반영이 알린 시각 기록에 끝내 지면 반영하지 않고 집기를 놓아 진행 중으로 답하고, 다음 운영자 환불이 조회로 완료하며 결제사 취소는 하나다")
	@Test
	void retry_whenConfirmKeepsLosing_releasesAndNextRetryCompletesByLookup() {
		Fixture fixture = reviewRefund(RefundReviewCode.UNSETTLED_TOO_LONG);
		notifyBeforePaymentSave.set(new NotifyBeforeSave(fixture.refundId(), refund -> true, Integer.MAX_VALUE));

		RefundRetryResult lost = retryRefundUseCase.retry(fixture.refundId());

		assertThat(lost.refundStatus()).isEqualTo(RefundRetryResult.Status.PENDING);
		assertThat(lost.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertThat(reload(fixture).getRetryStartedAt()).isNull();
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isZero();

		notifyBeforePaymentSave.set(null);
		assertThat(retryRefundUseCase.retry(fixture.refundId()).refundStatus())
			.isEqualTo(RefundRetryResult.Status.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(fixture)).hasSize(1);
		assertRefundedOnce(fixture);
	}

	// ── 헬퍼 ──

	/** 운영자 환불의 집기가 저장하려는 행. 결제사에 보낸 적 없는 환불이라 마지막으로 보낸 시각이 없다 */
	private static boolean isClaim(Refund refund) {
		return refund.getStatus() == RefundStatus.MANUAL_REVIEW
			&& refund.getRetryStartedAt() != null
			&& refund.getLastRequestedAt() == null;
	}

	/** 운영자 환불의 보내기 직전 확인이 저장하려는 행 */
	private static boolean isSendCheck(Refund refund) {
		return refund.getStatus() == RefundStatus.MANUAL_REVIEW
			&& refund.getRetryStartedAt() != null
			&& refund.getLastRequestedAt() != null
			&& refund.getPendingAnswer() == RefundPendingAnswer.NO_ANSWER;
	}

	/**
	 * 걸어 둔 조건에 맞으면, 저장하려는 트랜잭션이 커밋하기 전에 다른 트랜잭션으로 그 환불의 알린 시각을 커밋한다.
	 * 알림 쓰기 자체도 같은 저장을 거치므로 그 안에서는 다시 끼워 넣지 않는다.
	 */
	private void notifyIfArmed(AtomicReference<NotifyBeforeSave> armed, Refund saving, Long savingId) throws Exception {
		NotifyBeforeSave notify = armed.get();
		if (NOTIFYING.get() || notify == null) {
			return;
		}
		if (savingId != null && !notify.refundId().equals(savingId)) {
			return;
		}
		if (saving != null && !notify.when().test(saving)) {
			return;
		}
		if (notify.remaining().getAndDecrement() <= 0) {
			return;
		}
		LocalDateTime notifiedAt = LocalDateTime.now(clock);
		executor.submit(() -> {
			NOTIFYING.set(true);
			try {
				refundService.recordNotified(notify.refundId(), notifiedAt);
			} finally {
				NOTIFYING.set(false);
			}
		}).get(WAIT_SECONDS, TimeUnit.SECONDS);
		interleavedNotifies.incrementAndGet();
	}

	private Outcomes runConcurrently(Callable<RefundRetryResult> action)
		throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		List<RefundRetryResult> results = new CopyOnWriteArrayList<>();
		List<Exception> errors = new CopyOnWriteArrayList<>();
		ExecutorService pool = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			pool.submit(() -> {
				ready.countDown();
				try {
					start.await();
					results.add(action.call());
				} catch (Exception ex) {
					errors.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		assertThat(done.await(WAIT_SECONDS * 3, TimeUnit.SECONDS)).isTrue();
		pool.shutdown();
		return new Outcomes(results, errors);
	}

	/** 결제사 취소 내역에 이 환불의 취소가 하나이고 결제의 돌려준 금액이 그만큼만 올랐다 */
	private void assertRefundedOnce(Fixture fixture) {
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(pgCancels(fixture)).singleElement().extracting(FakePgCancel::amount)
			.isEqualTo((long)REFUND_AMOUNT);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
	}

	private List<FakePgCancel> pgCancels(Fixture fixture) {
		return pg.pgCancels(fixture.pgPaymentKey());
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 결제사에 보낸 적 없는 운영자 환불 대상 */
	private Fixture reviewRefund(RefundReviewCode reviewCode) {
		Fixture fixture = readyRefund();
		refundPersistence.overrideManualReview(fixture.refundId(), reviewCode);
		return fixture;
	}

	/** 오래전에 보낸 취소를 결제사가 거절해 넘어간 운영자 환불 대상. 운영자 환불은 새 키로 보낸다 */
	private Fixture rejectedLongAgo() {
		Fixture fixture = readyRefund();
		refundPersistence.overrideManualReview(fixture.refundId(), RefundReviewCode.PG_REFUND_REJECTED, REJECT_MESSAGE);
		refundPersistence.moveLastRequestedAt(fixture.refundId(), LocalDateTime.now(clock).minusHours(2));
		refundPersistence.overridePendingAnswer(fixture.refundId(), RefundPendingAnswer.REJECTED);
		return fixture;
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수한다 */
	private Fixture readyRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-retry-race-" + suffix;
		Payment payment = Payment.start(6_000L + suffix, 6_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-retry-race-" + suffix, "idem-retry-race-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-retry-race-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "retry-race-" + suffix);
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

	/**
	 * 운영자 환불의 저장 직전에 끼워 넣을 알림 쓰기.
	 *
	 * @param when      그 저장이 끼워 넣을 전이인지
	 * @param remaining 끼워 넣을 남은 횟수
	 */
	private record NotifyBeforeSave(Long refundId, Predicate<Refund> when, AtomicInteger remaining) {

		NotifyBeforeSave(Long refundId, Predicate<Refund> when, int times) {
			this(refundId, when, new AtomicInteger(times));
		}
	}

	private record Outcomes(List<RefundRetryResult> results, List<Exception> errors) {
	}

	private record Fixture(Long paymentId, Long refundId, String pgPaymentKey) {
	}
}
