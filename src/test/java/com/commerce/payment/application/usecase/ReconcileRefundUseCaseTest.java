package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.DispatchRefundUseCaseTest.MovableClock;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

/**
 * 환불 대사가 건마다 집고 조회한 뒤 판정대로 하는 흐름을 본다. 인증 실패에서만 그 차례를 멈추고, 한 건의 실패나
 * 경합은 다음 건으로 넘기며, 밀림을 배치 이름으로 알리는지 본다.
 *
 * <p>정책은 진짜를 쓴다. 간격표는 창이 하나만 나오게 두어 조회가 한 벌만 돈다.
 */
@ExtendWith(MockitoExtension.class)
class ReconcileRefundUseCaseTest {

	private static final int THRESHOLD = 2;
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);
	private static final String PG_PAYMENT_KEY = "pg-reconcile-unit";

	@Mock
	private RefundRepository refundRepository;
	@Mock
	private PaymentRepository paymentRepository;
	@Mock
	private RefundService refundService;
	@Mock
	private PaymentGatewayPort paymentGatewayPort;
	@Mock
	private SendRefundUseCase sendRefundUseCase;
	@Mock
	private PgAuthFailureAlert pgAuthFailureAlert;
	@Mock
	private NotificationPort notificationPort;

	private MovableClock clock;
	private ReconcileRefundUseCase useCase;

	@BeforeEach
	void setUp() {
		clock = new MovableClock(NOW);
		RefundPostProcessPolicy policy = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), Duration.ofHours(1), THRESHOLD);
		useCase = new ReconcileRefundUseCase(refundRepository, paymentRepository, refundService, paymentGatewayPort,
			sendRefundUseCase, pgAuthFailureAlert, notificationPort, policy, new ContentionRetry(), clock);
	}

	@DisplayName("간격표가 된 결과를 모르는 환불과 보낸 지 90초가 지난 환불 중 열린 지 1시간이 안 된 것을 고른다")
	@Test
	void reconcile_selectsWithPolicyBoundaries() {
		givenTargets(0);

		useCase.reconcile();

		then(refundRepository).should().findUnknownReconcileTargets(
			0, Integer.MAX_VALUE, NOW.minusSeconds(10), NOW.minusHours(1));
		then(refundRepository).should().findInProgressReconcileTargets(NOW.minusSeconds(90), NOW.minusHours(1));
	}

	@DisplayName("판정이 다시 보내라고 하면 집기의 근거와 그 키로 보낸다")
	@Test
	void reconcile_whenDecidedToResend_sendsWithClaimBasisAndKey() {
		givenTargets(1);
		Refund claimed = givenClaimed(1L);
		givenLookup(lookupNone());
		given(refundService.applyLookup(eq(1L), eq(claimed.basis()), any(), any()))
			.willReturn(Optional.of(RefundSendKey.NEW));
		given(sendRefundUseCase.send(anyLong(), any(), any())).willReturn(SendOutcome.CALLED);

		useCase.reconcile();

		then(sendRefundUseCase).should().send(1L, claimed.basis(), RefundSendKey.NEW);
		then(pgAuthFailureAlert).should().onAuthPassed();
	}

	@DisplayName("판정이 다시 보내라고 하지 않으면 보내지 않는다")
	@Test
	void reconcile_whenNotDecidedToResend_doesNotSend() {
		givenTargets(1);
		givenClaimed(1L);
		givenLookup(lookupNone());
		given(refundService.applyLookup(anyLong(), any(), any(), any())).willReturn(Optional.empty());

		useCase.reconcile();

		then(sendRefundUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("다른 흐름이 먼저 집어 낙관 락에 지면 조회하지 않고 다음 건으로 간다")
	@Test
	void reconcile_whenClaimLoses_skipsLookup() {
		givenTargets(2);
		given(refundService.claimForReconcile(eq(1L), any(), any()))
			.willThrow(new PaymentException(PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED));
		given(refundService.claimForReconcile(eq(2L), any(), any())).willReturn(Optional.empty());

		useCase.reconcile();

		then(paymentGatewayPort).shouldHaveNoInteractions();
		then(refundService).should().claimForReconcile(eq(2L), any(), any());
	}

	@DisplayName("조회 결과 반영이 낙관 락에 지면 세 번까지 다시 하고, 다 지면 보내지 않는다")
	@Test
	void reconcile_whenApplyKeepsLosing_retriesThreeTimesWithoutSending() {
		givenTargets(1);
		givenClaimed(1L);
		givenLookup(lookupNone());
		given(refundService.applyLookup(anyLong(), any(), any(), any()))
			.willThrow(new PaymentException(PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED));

		assertThatCode(useCase::reconcile).doesNotThrowAnyException();

		then(refundService).should(times(3)).applyLookup(anyLong(), any(), any(), any());
		then(sendRefundUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("한 건이 예외로 끝나도 다음 건을 집는다")
	@Test
	void reconcile_whenOneFails_reconcilesNext() {
		givenTargets(2);
		given(refundService.claimForReconcile(eq(1L), any(), any())).willThrow(new IllegalStateException("깨짐"));
		given(refundService.claimForReconcile(eq(2L), any(), any())).willReturn(Optional.empty());

		assertThatCode(useCase::reconcile).doesNotThrowAnyException();

		then(refundService).should().claimForReconcile(eq(2L), any(), any());
	}

	@DisplayName("조회가 인증 실패를 받으면 알리고, 반영하지 않으며 그 차례의 나머지를 부르지 않는다")
	@Test
	void reconcile_whenLookupAuthFails_alertsAndStopsRound() {
		givenTargets(2);
		givenClaimed(1L);
		givenLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "UNAUTHORIZED_KEY", true, false));

		useCase.reconcile();

		then(pgAuthFailureAlert).should().onAuthFailure("UNAUTHORIZED_KEY");
		then(refundService).should(never()).applyLookup(anyLong(), any(), any(), any());
		then(refundService).should(never()).claimForReconcile(eq(2L), any(), any());
	}

	@DisplayName("다시 보낸 취소가 인증 실패를 받으면 그 차례의 나머지를 부르지 않는다")
	@Test
	void reconcile_whenResendAuthFails_stopsRound() {
		givenTargets(2);
		givenClaimed(1L);
		givenLookup(lookupNone());
		given(refundService.applyLookup(anyLong(), any(), any(), any())).willReturn(Optional.of(RefundSendKey.NEW));
		given(sendRefundUseCase.send(anyLong(), any(), any())).willReturn(SendOutcome.AUTH_FAILED);

		useCase.reconcile();

		then(refundService).should(never()).claimForReconcile(eq(2L), any(), any());
	}

	@DisplayName("대상 수가 밀림 기준을 넘으면 환불 대사 이름으로 알리고 1시간 안에는 다시 알리지 않는다")
	@Test
	void reconcile_whenBacklogged_alertsWithBatchNameOncePerHour() {
		givenTargets(THRESHOLD + 1);
		given(refundService.claimForReconcile(anyLong(), any(), any())).willReturn(Optional.empty());

		useCase.reconcile();
		clock.move(Duration.ofMinutes(59));
		useCase.reconcile();

		then(notificationPort).should(times(1)).notifyReconcileBacklog("환불 대사", THRESHOLD + 1, THRESHOLD);
	}

	@DisplayName("밀림 알림이 실패해도 그 차례의 대상을 끝까지 집는다")
	@Test
	void reconcile_whenBacklogAlertFails_stillClaimsEveryTarget() {
		givenTargets(THRESHOLD + 1);
		given(refundService.claimForReconcile(anyLong(), any(), any())).willReturn(Optional.empty());
		willThrow(new IllegalStateException("통지 실패"))
			.given(notificationPort).notifyReconcileBacklog(anyString(), anyInt(), anyInt());

		assertThatCode(useCase::reconcile).doesNotThrowAnyException();

		then(refundService).should(times(THRESHOLD + 1)).claimForReconcile(anyLong(), any(), any());
	}

	private void givenTargets(int count) {
		List<RefundTarget> targets = LongStream.rangeClosed(1, count)
			.mapToObj(id -> new RefundTarget(id, RefundStatus.UNKNOWN, 0, 0, NOW.minusMinutes(1)))
			.toList();
		given(refundRepository.findUnknownReconcileTargets(anyInt(), anyInt(), any(), any())).willReturn(targets);
		given(refundRepository.findInProgressReconcileTargets(any(), any())).willReturn(List.of());
	}

	private Refund givenClaimed(Long refundId) {
		Refund refund = Refund.open(10L, null, "RF-" + "0".repeat(31) + refundId, RefundRequester.SYSTEM,
			"system-key", 1_000, RefundReason.ORDER_CANCELED);
		ReflectionTestUtils.setField(refund, "id", refundId);
		given(refundService.claimForReconcile(eq(refundId), any(), any())).willReturn(Optional.of(refund));
		Payment payment = mock(Payment.class);
		lenient().when(payment.getPgPaymentKey()).thenReturn(PG_PAYMENT_KEY);
		given(paymentRepository.findById(10L)).willReturn(Optional.of(payment));
		return refund;
	}

	private void givenLookup(PgRefundLookupResult result) {
		given(paymentGatewayPort.findRefundCancel(eq(PG_PAYMENT_KEY), anyString(), anyLong(),
			eq(PgCallSource.BATCH))).willReturn(result);
	}

	private static PgRefundLookupResult lookupNone() {
		return new PgRefundLookupResult(PgRefundLookup.none(10_000L), null, false, false);
	}
}
