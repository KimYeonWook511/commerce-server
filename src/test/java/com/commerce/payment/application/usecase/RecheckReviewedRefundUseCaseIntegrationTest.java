package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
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
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 사람이 처리로 넘긴 환불 중 결제사에 보낸 적 있는 것만 10분마다 조회해, 이 환불의 결제사 취소가 보이면 완료하고 완료
 * 알림이 나가는지 실제 DB 위에서 본다. 결제사 취소가 둘 이상 보인 완료도 여기서 본다.
 *
 * <p>시계는 테스트가 정하고 옮기며, 배치는 직접 부른다. 넘긴 환불은 열린 지 55분 직전에 발송 배치가 보내고 대사를
 * 거치지 않은 채 1시간에 넘어간 것으로 만든다. 그래서 넘긴 뒤 조회의 기준 시각은 보낸 때다.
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
class RecheckReviewedRefundUseCaseIntegrationTest {

	private static final int APPROVED_AMOUNT = 30_000;
	private static final int REFUND_AMOUNT = 10_000;
	private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 10, 0);
	/** 발송 배치가 보내는 때. 보내기 멈춤 직전이다 */
	private static final LocalDateTime SENT = OPENED.plusMinutes(54).plusSeconds(50);
	private static final LocalDateTime HAND_OVER = OPENED.plusHours(1);
	/** 보낸 때부터 넘긴 뒤 조회 간격이 꼭 찬 때 */
	private static final LocalDateTime RECHECK_DUE = SENT.plusMinutes(10);

	@Autowired
	private RecheckReviewedRefundUseCase recheckReviewedRefundUseCase;

	@Autowired
	private HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private NotifyRefundUseCase notifyRefundUseCase;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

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
	private Logger refundServiceLogger;
	private ListAppender<ILoggingEvent> logs;
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();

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
		willAnswer(invocation -> now.get().atZone(ZoneId.systemDefault()).toInstant()).given(clock).instant();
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

	@DisplayName("넘긴 환불은 보낸 때부터 10분이 지나야 조회하고, 이 환불의 결제사 취소가 보이면 새 취소 없이 완료하고 돌려준 금액을 올린다")
	@Test
	void recheck_whenPgCancelFoundAfterInterval_completesWithoutNewCancel() {
		Fixture fixture = reviewedAfterSend(CancelReply.processThenLoseAnswer());

		now.set(RECHECK_DUE);
		recheckReviewedRefundUseCase.recheck();
		assertThat(pg.refundLookupCalls()).isZero();

		now.set(RECHECK_DUE.plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(refund.getPgTransactionId()).isEqualTo(pg.pgCancels(fixture.pgPaymentKey()).get(0).transactionKey());
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
	}

	@DisplayName("넘긴 뒤 조회로 완료된 환불은 다음 통지 차례에 직접 돌려주지 말라는 완료 알림이 나가고 사람이 처리 알림은 나가지 않는다")
	@Test
	void recheck_thenNotify_sendsCompletionNotice() {
		Fixture fixture = reviewedAfterSend(CancelReply.processThenLoseAnswer());
		now.set(RECHECK_DUE.plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();

		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should().notifyRefundCompleted(fixture.orderId(), fixture.paymentNumber(),
			reload(fixture).getRefundKey(), RefundReviewCode.UNSETTLED_TOO_LONG, false);
		then(notificationPort).should(never()).notifyManualReviewRequired(anyLong(), anyString(), anyString());
	}

	@DisplayName("한 번도 보내지 않고 넘어간 환불은 넘긴 뒤 조회가 조회하지 않는다")
	@Test
	void recheck_whenNeverSent_doesNotLookUp() {
		Fixture fixture = readyRefund();
		now.set(HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);

		now.set(HAND_OVER.plusHours(2));
		recheckReviewedRefundUseCase.recheck();

		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(reload(fixture).getReconcileCount()).isZero();
	}

	@DisplayName("이 환불의 취소가 보이지 않거나 금액이 다르거나 조회가 실패하면 그대로 두고, 새 취소 없이 10분마다 다시 조회한다")
	@Test
	void recheck_whenNotFound_leavesAndRetriesEveryTenMinutes() {
		Fixture fixture = reviewedAfterSend(CancelReply.lostBeforeArrival());

		now.set(RECHECK_DUE.plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();
		assertThat(pg.refundLookupCalls()).isEqualTo(1);

		pg.addPgCancel(fixture.pgPaymentKey(), reload(fixture).getRefundKey(), true, REFUND_AMOUNT - 1);
		now.set(now.get().plusMinutes(10));
		recheckReviewedRefundUseCase.recheck();
		assertThat(pg.refundLookupCalls()).as("간격이 꼭 찼을 때").isEqualTo(1);
		now.set(now.get().plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();
		assertThat(pg.refundLookupCalls()).isEqualTo(2);

		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));
		now.set(now.get().plusMinutes(10).plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();

		Refund refund = reload(fixture);
		assertThat(pg.refundLookupCalls()).isEqualTo(3);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReconcileCount()).isEqualTo(3);
		assertThat(pg.cancelCalls()).isEqualTo(1);
	}

	@DisplayName("넘긴 뒤 조회에 이 환불의 결제사 취소가 둘 보이면 완료하고 이중 취소 표시와 두 거래 키를 남기며, 두 안내가 실린 완료 알림이 성공할 때까지 나간다")
	@Test
	void recheck_whenTwoPgCancelsFound_completesWithDuplicateMarkAndNotifiesUntilSent() {
		Fixture fixture = reviewedAfterSend(CancelReply.processThenLoseAnswer());
		String refundKey = reload(fixture).getRefundKey();
		pg.addPgCancel(fixture.pgPaymentKey(), refundKey, true, REFUND_AMOUNT);
		List<String> transactionKeys = pg.pgCancels(fixture.pgPaymentKey()).stream()
			.map(FakePaymentGateway.FakePgCancel::transactionKey).toList();

		now.set(RECHECK_DUE.plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.isPgDuplicateCancel()).isTrue();
		assertThat(refund.getPgDuplicateDetail()).contains(transactionKeys);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message).contains("refundId=" + fixture.refundId()));

		willThrow(new IllegalStateException("전송 실패")).willAnswer(invocation -> null)
			.given(notificationPort).notifyRefundCompleted(anyLong(), anyString(), anyString(), any(), anyBoolean());
		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should(times(2)).notifyRefundCompleted(fixture.orderId(), fixture.paymentNumber(),
			refundKey, RefundReviewCode.UNSETTLED_TOO_LONG, true);
		assertThat(reload(fixture).getCompletionNotifyAt()).isNotNull();
	}

	@DisplayName("사람이 처리를 거치지 않은 환불도 완료를 정할 때 결제사 취소가 둘 보이면 이중 취소로 완료하고 그 안내만 실린 완료 알림이 나간다")
	@Test
	void reconcile_whenTwoPgCancelsFound_completesWithDuplicateMarkAndNotifies() {
		Fixture fixture = readyRefund();
		String refundKey = reload(fixture).getRefundKey();
		pg.answerCancel(CancelReply.processThenLoseAnswer());
		now.set(OPENED.plusSeconds(11));
		dispatchRefundUseCase.dispatch();
		pg.addPgCancel(fixture.pgPaymentKey(), refundKey, true, REFUND_AMOUNT);

		now.set(now.get().plusSeconds(11));
		reconcileRefundUseCase.reconcile();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.isPgDuplicateCancel()).isTrue();
		assertThat(refund.getReviewCode()).isNull();

		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should()
			.notifyRefundCompleted(fixture.orderId(), fixture.paymentNumber(), refundKey, null, true);
	}

	@DisplayName("조회가 인증 실패를 받으면 그 차례의 나머지 환불을 조회하지 않고 알리며 그대로 둔다")
	@Test
	void recheck_whenLookupAuthFails_stopsRoundAndAlerts() {
		Fixture first = reviewedAfterSend(CancelReply.lostBeforeArrival());
		Fixture second = reviewedAfterSend(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "INVALID_API_KEY", true, false));

		now.set(RECHECK_DUE.plusSeconds(1));
		recheckReviewedRefundUseCase.recheck();

		assertThat(pg.refundLookupCalls()).isEqualTo(1);
		assertThat(reload(first).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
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

	/**
	 * 발송 배치가 55분 직전에 보낸 뒤 1시간에 넘어간 환불. 대사는 거치지 않는다. 결제사는 그 뒤 처리하는 답으로
	 * 돌아온다.
	 */
	private Fixture reviewedAfterSend(CancelReply reply) {
		Fixture fixture = readyRefund();
		String refundKey = reload(fixture).getRefundKey();
		pg.answerCancel(request -> request.refundKey().equals(refundKey) ? reply : CancelReply.process());
		now.set(SENT);
		dispatchRefundUseCase.dispatch();
		pg.answerCancel(CancelReply.process());
		now.set(HAND_OVER);
		handOverOverdueRefundUseCase.handOver();
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		return fixture;
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수하고 열린 시각을 정한다 */
	private Fixture readyRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-recheck-" + suffix;
		Payment payment = Payment.start(5_000L + suffix, 5_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-recheck-" + suffix, "idem-recheck-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-recheck-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "recheck-key-" + suffix);
		paymentPersistence.save(saved);
		Refund savedRefund = refundPersistence.save(refund);
		refundPersistence.moveCreatedAt(savedRefund.getId(), OPENED);
		return new Fixture(saved.getId(), savedRefund.getId(), saved.getOrderId(), saved.getPaymentNumber(),
			pgPaymentKey);
	}

	private record Fixture(Long paymentId, Long refundId, Long orderId, String paymentNumber, String pgPaymentKey) {
	}
}
