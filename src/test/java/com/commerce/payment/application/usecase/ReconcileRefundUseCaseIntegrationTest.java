package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 환불 대사가 고르는 시간 경계, 조회한 뒤 판정대로 하는 것, 인증 실패 때 그 차례를 멈추는 것을 실제 DB 위에서 본다.
 * 시계는 테스트가 정하고 옮기며, 배치는 차례 간격대로 직접 부른다. 결과를 모르는 환불은 발송 배치로 보내 만든다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class ReconcileRefundUseCaseIntegrationTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 10, 0);
	/** 발송 배치가 보내는 때. 보낸 시각이 간격표와 유예의 기준이 된다 */
	private static final LocalDateTime SENT = OPENED.plusSeconds(11);

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private RefundService refundService;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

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
	private Logger refundServiceLogger;
	private ListAppender<ILoggingEvent> logs;
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();
	private final ConcurrentLinkedDeque<LocalDateTime> nextReads = new ConcurrentLinkedDeque<>();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		now.set(OPENED);
		nextReads.clear();
		willAnswer(invocation -> {
			LocalDateTime read = nextReads.poll();
			return (read != null ? read : now.get()).atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
		pgAuthFailureAlert.onAuthPassed();
		refundServiceLogger = (Logger)LoggerFactory.getLogger(RefundService.class);
		logs = new ListAppender<>();
		logs.start();
		refundServiceLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		refundServiceLogger.detachAppender(logs);
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	// ── 다시 집는 때 ─────────────────────────────────────────────

	@DisplayName("결과를 모르는 환불을 다시 집는 간격이 10초, 30초, 2분, 5분, 10분, 그 뒤 10분이다")
	@Test
	void reconcile_picksUnknownByIntervalSchedule() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());
		// 조회가 답하지 않아 결과를 모르는 채로 남는다.
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		LocalDateTime base = SENT;
		List<Duration> intervals = List.of(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(2),
			Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(10));
		for (int round = 0; round < intervals.size(); round++) {
			now.set(base.plus(intervals.get(round)));
			reconcileRefundUseCase.reconcile();
			assertThat(pg.refundLookupCalls()).as("간격이 꼭 찼을 때 round=%d", round).isEqualTo(round);

			now.set(base.plus(intervals.get(round)).plusSeconds(1));
			reconcileRefundUseCase.reconcile();
			assertThat(pg.refundLookupCalls()).as("간격이 지난 뒤 round=%d", round).isEqualTo(round + 1);
			base = now.get();
		}
		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getReconcileCount()).isEqualTo(intervals.size());
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("집기만 커밋되고 결제사를 부르지 않은 환불은 보낸 지 90초가 안 되면 집지 않고, 지나면 조회한 뒤 같은 키로 다시 보내 완료한다")
	@Test
	void reconcile_whenClaimedButNeverCalled_resendsSameKeyAfterGrace() {
		Fixture fixture = readyRefund();
		refundService.claimForSend(fixture.refundId(), reload(fixture).basis(), RefundSendKey.SAME, SENT);

		now.set(SENT.plusSeconds(90));
		reconcileRefundUseCase.reconcile();
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);

		now.set(SENT.plusSeconds(91));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelRequests()).singleElement()
			.extracting(PgCancelRequest::pgIdempotencyKey).isEqualTo(refund.getRefundKey() + "-0");
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
	}

	@DisplayName("답을 받지 못한 환불도 먼저 조회하고, 이 환불의 취소가 이미 있으면 다시 보내지 않고 완료한다")
	@Test
	void reconcile_whenNoAnswerButPgCanceled_completesWithoutResending() {
		Fixture fixture = unknownRefund(CancelReply.processThenLoseAnswer());

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
	}

	@DisplayName("열린 지 1시간이 된 결과를 모르는 환불은 고르지 않는다")
	@Test
	void reconcile_skipsUnknownAtHandOver() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());

		now.set(OPENED.plusHours(1));
		reconcileRefundUseCase.reconcile();

		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(reload(fixture).getReconcileCount()).isZero();
	}

	// ── 조회로 정하기 ─────────────────────────────────────────────

	@DisplayName("결제사가 오류 코드로 처리하지 않았다고 답한 뒤 조회에 이 환불의 취소가 없으면 시도 번호를 올린 새 키로 한 번 보낸다")
	@Test
	void reconcile_whenRejectedAndNotFound_resendsOnceWithNewKey() {
		Fixture fixture = unknownRefund(CancelReply.answer(FakePaymentGateway.cancelError("INVALID_REQUEST",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false)));
		pg.answerCancel(CancelReply.process());

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.getAttemptSeq()).isEqualTo(1);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey)
			.containsExactly(refund.getRefundKey() + "-0", refund.getRefundKey() + "-1");
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
	}

	@DisplayName("조회가 실패하면 다시 보내지 않고 그대로 둔다")
	@Test
	void reconcile_whenLookupUnanswered_leavesWithoutSending() {
		Fixture fixture = unknownRefund(CancelReply.answer(FakePaymentGateway.cancelError("INVALID_REQUEST",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false)));
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("이 환불의 표시가 붙은 취소의 금액이 다르면 다시 보내지 않고 그 차례에 사람이 처리로 넘기며 에러 로그를 남긴다")
	@Test
	void reconcile_whenMarkedCancelHasOtherAmount_handsOverWithoutSending() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());
		pg.addPgCancel(fixture.pgPaymentKey(), reload(fixture).getRefundKey(), true, REFUND_AMOUNT - 1);

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
		assertThat(refund.getReviewDetail()).isNull();
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message).contains("refundId=" + fixture.refundId()));
	}

	@DisplayName("이 환불의 표시가 붙은 취소가 끝나지 않았으면 보내지 않고 결과를 모르는 채로 두며, 다음 차례에도 보내지 않는다")
	@Test
	void reconcile_whenMarkedCancelNotDone_holdsWithoutSending() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());
		pg.addPgCancel(fixture.pgPaymentKey(), reload(fixture).getRefundKey(), false, REFUND_AMOUNT);

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message).contains("refundId=" + fixture.refundId()));

		now.set(now.get().plusSeconds(31));
		reconcileRefundUseCase.reconcile();

		assertThat(reload(fixture).getReconcileCount()).isEqualTo(2);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("결제사가 이미 취소됐다고 답했고 조회에 이 환불의 취소가 없으면 그 차례에 완료되지 않음으로 넘기고 그 답의 뜻을 남긴다")
	@Test
	void reconcile_whenClaimedCanceledAndNotFound_handsOver() {
		Fixture fixture = unknownRefund(CancelReply.answer(FakePaymentGateway.cancelError("ALREADY_CANCELED_PAYMENT",
			"이미 취소된 결제 입니다.", PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED), false)));

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
		assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(refund.rejectReason()).isNull();
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.CLAIMED_CANCELED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("결제사가 처리하지 않았다고 답한 뒤 조회에 이 환불의 취소가 없고 잔액이 모자라면 그 차례에 사람이 처리로 넘긴다")
	@Test
	void reconcile_whenRejectedAndBalanceShort_handsOver() {
		Fixture fixture = unknownRefund(CancelReply.answer(FakePaymentGateway.cancelError("INVALID_REQUEST",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false)));
		pg.addPgCancel(fixture.pgPaymentKey(), null, true, APPROVED_AMOUNT);

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("답을 받지 못했거나 결제사가 처리했다고 답한 환불은 조회에 이 환불의 취소가 없고 잔액이 모자라도 사람이 처리로 넘기지 않는다")
	@Test
	void reconcile_whenAnsweredOrNoAnswerAndBalanceShort_doesNotHandOver() {
		Fixture noAnswer = unknownRefund(CancelReply.lostBeforeArrival());
		Fixture mismatched = unknownRefund(CancelReply.answer(
			FakePaymentGateway.cancelAnswered(PgCancelAnswer.undetermined(RefundPendingAnswer.ANSWER_MISMATCH))));
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.none(0), null, false, false));
		pg.answerCancel(CancelReply.lostBeforeArrival());

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund resent = reload(noAnswer);
		assertThat(resent.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(resent.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey)
			.filteredOn(key -> key.startsWith(resent.getRefundKey())).containsExactly(
				resent.getRefundKey() + "-0", resent.getRefundKey() + "-0");
		Refund held = reload(mismatched);
		assertThat(held.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(held.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
		assertThat(pg.cancelRequests()).filteredOn(request -> request.refundKey().equals(held.getRefundKey()))
			.hasSize(1);
	}

	// ── 보내기 멈춤 ───────────────────────────────────────────────

	@DisplayName("열린 지 55분이 지난 결과를 모르는 환불은 조회만 하고 다시 보내지 않는다")
	@Test
	void reconcile_afterSendStop_onlyLooksUp() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());

		now.set(OPENED.plusMinutes(56));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getReconcileCount()).isEqualTo(1);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("55분 전에 고른 환불이라도 조회 뒤 반영하는 순간 55분이 지났으면 조회만 하고 다시 보내지 않는다")
	@Test
	void reconcile_whenSendStopPassesAfterSelection_onlyLooksUp() {
		Fixture fixture = unknownRefund(CancelReply.lostBeforeArrival());
		// 고르는 때와 집는 때는 54분 59초를, 그 뒤에는 55분을 읽는다.
		nextReads.add(OPENED.plusMinutes(54).plusSeconds(59));
		nextReads.add(OPENED.plusMinutes(54).plusSeconds(59));
		now.set(OPENED.plusMinutes(55));

		reconcileRefundUseCase.reconcile();

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	// ── 인증 실패 ─────────────────────────────────────────────────

	@DisplayName("조회가 인증 실패를 받으면 그 차례의 나머지 환불을 조회하지 않고 알리며 그대로 둔다")
	@Test
	void reconcile_whenLookupAuthFails_stopsRoundAndAlerts() {
		Fixture first = unknownRefund(CancelReply.lostBeforeArrival());
		Fixture second = unknownRefund(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "INVALID_API_KEY", true, false));

		now.set(SENT.plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(pg.cancelCalls()).isEqualTo(2);
		assertThat(reload(first).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(reload(second).getReconcileCount()).isZero();
		then(notificationPort).should().notifyPgAuthFailure(eq("INVALID_API_KEY"), any());
	}

	// ── 헬퍼 ──

	private List<String> errorLogs() {
		return logs.list.stream()
			.filter(event -> event.getLevel() == Level.ERROR)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 발송 배치로 보내 그 답으로 결과를 모르는 환불을 만든다. 결제사는 그 뒤 처리하는 답으로 돌아온다 */
	private Fixture unknownRefund(CancelReply reply) {
		Fixture fixture = readyRefund();
		String refundKey = reload(fixture).getRefundKey();
		pg.answerCancel(request -> request.refundKey().equals(refundKey) ? reply : CancelReply.process());
		now.set(SENT);
		dispatchRefundUseCase.dispatch();
		pg.answerCancel(CancelReply.process());
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		return fixture;
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수하고 열린 시각을 정한다 */
	private Fixture readyRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-reconcile-refund-" + suffix;
		Payment payment = Payment.start(7_000L + suffix, 8_000L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-reconcile-refund-" + suffix, "idem-reconcile-refund-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-reconcile-refund-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "reconcile-refund-key-" + suffix);
		paymentPersistence.save(saved);
		Refund savedRefund = refundPersistence.save(refund);
		refundPersistence.moveCreatedAt(savedRefund.getId(), OPENED);
		return new Fixture(saved.getId(), savedRefund.getId(), pgPaymentKey);
	}

	private record Fixture(Long paymentId, Long refundId, String pgPaymentKey) {
	}
}
