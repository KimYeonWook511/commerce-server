package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.atLeastOnce;

import java.time.Clock;
import java.time.Duration;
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
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 열린 지 1시간이 된 완료가 아닌 환불이 결제사를 부르지 않고 사람이 처리로 넘어가고, 다음 통지 차례에 운영자 알림이
 * 나가는지를 실제 DB 위에서 본다. 시계는 테스트가 정하고 옮기며, 배치는 차례 간격대로 직접 부른다.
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
class HandOverOverdueRefundUseCaseIntegrationTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 10, 0);
	private static final LocalDateTime HAND_OVER = OPENED.plusHours(1);
	/** 배치 차례 사이의 쉼과 한 차례가 도는 시간 */
	private static final Duration ROUND = Duration.ofSeconds(11);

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
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("보낸 적 없는 환불, 결과를 모르는 환불, 보낸 지 90초가 안 된 환불 모두 열린 지 1시간이 되면 결제사를 부르지 않고 사람이 처리로 넘어간다")
	@Test
	void handOver_atHour_handsOverEveryUnsettledWithoutCallingPg() {
		Fixture ready = memberRefund();
		Fixture unknown = memberRefund();
		refundPersistence.overrideStatus(unknown.refundId(), RefundStatus.UNKNOWN);
		Fixture inProgress = memberRefund();
		refundPersistence.overrideStatus(inProgress.refundId(), RefundStatus.IN_PROGRESS);
		refundPersistence.moveLastRequestedAt(inProgress.refundId(), HAND_OVER.minusSeconds(30));
		List<Fixture> fixtures = List.of(ready, unknown, inProgress);

		now.set(HAND_OVER.minusNanos(1_000));
		handOverOverdueRefundUseCase.handOver();
		assertThat(fixtures).allSatisfy(fixture ->
			assertThat(reload(fixture).getStatus()).isNotEqualTo(RefundStatus.MANUAL_REVIEW));

		now.set(HAND_OVER);
		handOverOverdueRefundUseCase.handOver();

		assertThat(fixtures).allSatisfy(fixture -> {
			Refund refund = reload(fixture);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
			assertThat(refund.getReviewDetail()).isNull();
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
		});
		assertThat(reload(inProgress).getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		assertThat(pg.cancelCalls()).isZero();
		assertThat(pg.refundLookupCalls()).isZero();
	}

	@DisplayName("넘어간 환불은 다음 통지 차례에 운영자 환불 안내와 환불 번호, 완료되지 않았다는 이유가 실린 알림으로 운영자에게 알려진다")
	@Test
	void handOver_thenNextNotifyRound_alertsOperatorWithRetryGuidance() {
		Fixture fixture = memberRefund();
		now.set(HAND_OVER);
		handOverOverdueRefundUseCase.handOver();

		now.set(HAND_OVER.plusMinutes(10));
		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should().notifyManualReviewRequired(eq(fixture.orderId()), eq(fixture.paymentNumber()),
			argThat(reason -> reason.contains("운영자 환불") && reason.contains("환불 번호: " + fixture.refundId())
				&& reason.contains("이유: " + RefundReviewReason.NOT_COMPLETED.name())
				&& !reason.contains("상점관리자") && !reason.contains("돌려줘야")));
	}

	@DisplayName("받아들이지 않은 결제 시도의 환불도 결제사가 답하지 않는 동안 배치가 여러 차례 돌아도 진행 중이고, 1시간이 되면 넘어가 다음 통지 차례에 알려진다")
	@Test
	void rounds_whenPgSilentForRejectedAttemptRefund_handOverAtHourAndAlert() {
		Fixture fixture = systemRefund();
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		roundsUntil(HAND_OVER, fixture);
		assertThat(pg.cancelCalls()).isPositive();
		assertThat(pg.refundLookupCalls()).isPositive();

		roundsUntil(HAND_OVER.plus(ROUND), fixture);
		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).isEmpty();

		now.set(now.get().plusMinutes(10));
		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(fixture.orderId()), eq(fixture.paymentNumber()), anyString());
	}

	@DisplayName("결제사 인증 실패가 1시간 넘게 이어지면 1시간 넘기기가 그 환불을 넘긴다")
	@Test
	void rounds_whenAuthFailureLastsAnHour_handsOver() {
		Fixture fixture = memberRefund();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("UNAUTHORIZED_KEY",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), true)));
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "UNAUTHORIZED_KEY", true, false));

		roundsUntil(HAND_OVER, fixture);
		roundsUntil(HAND_OVER.plus(ROUND), fixture);

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).isEmpty();
		then(notificationPort).should(atLeastOnce()).notifyPgAuthFailure(eq("UNAUTHORIZED_KEY"), any());
	}

	// ── 헬퍼 ──

	/**
	 * 차례 간격대로 시계를 옮기며 발송 배치·환불 대사·1시간 넘기기를 부른다. 열린 지 1시간이 되기 전에는 사람이 처리로
	 * 넘어가지 않는지 차례마다 본다.
	 */
	private void roundsUntil(LocalDateTime end, Fixture fixture) {
		while (now.get().isBefore(end)) {
			now.set(now.get().plus(ROUND));
			dispatchRefundUseCase.dispatch();
			reconcileRefundUseCase.reconcile();
			handOverOverdueRefundUseCase.handOver();
			if (now.get().isBefore(HAND_OVER)) {
				assertThat(reload(fixture).getStatus()).as("at %s", now.get()).isNotEqualTo(RefundStatus.MANUAL_REVIEW);
			}
		}
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수하고 열린 시각을 정한다 */
	private Fixture memberRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-hand-over-" + suffix;
		Payment payment = Payment.start(6_000L + suffix, 6_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-hand-over-" + suffix, "idem-hand-over-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-hand-over-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "hand-over-key-" + suffix);
		paymentPersistence.save(saved);
		return fixtureOf(saved, refundPersistence.save(refund), pgPaymentKey);
	}

	/** 결제수단이 받아들일 수 없어 받아들이지 않은 결제 시도와, 승인 금액 전부를 돌려줄 시스템 환불 */
	private Fixture systemRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-hand-over-rejected-" + suffix;
		Payment payment = Payment.start(6_000L + suffix, 6_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-hand-over-rejected-" + suffix, "idem-hand-over-rejected-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		Payment saved = paymentPersistence.save(payment);
		Refund refund = saved.reject(PaymentCloseCode.METHOD_NOT_ALLOWED,
			approvalOf(saved, APPROVED_AMOUNT, "pg-tx-hand-over-rejected-" + suffix)).orElseThrow();
		paymentPersistence.save(saved);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);
		return fixtureOf(saved, refundPersistence.save(refund), pgPaymentKey);
	}

	private Fixture fixtureOf(Payment payment, Refund refund, String pgPaymentKey) {
		refundPersistence.moveCreatedAt(refund.getId(), OPENED);
		return new Fixture(refund.getId(), payment.getOrderId(), payment.getPaymentNumber(), pgPaymentKey);
	}

	private record Fixture(Long refundId, Long orderId, String paymentNumber, String pgPaymentKey) {
	}
}
