package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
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
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.DispatchRefundUseCaseTest.MovableClock;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

/**
 * 넘긴 뒤 조회가 건마다 집고 조회한 뒤 집기의 근거로 반영하는 흐름을 본다. 인증 실패에서만 그 차례를 멈추고, 한 건의
 * 실패나 경합은 다음 건으로 넘기며, 반영이 경합에 지면 세 번까지 다시 하는지 본다. 정책은 진짜를 쓴다.
 */
@ExtendWith(MockitoExtension.class)
class RecheckReviewedRefundUseCaseTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);
	private static final String PG_PAYMENT_KEY = "pg-recheck-unit";

	@Mock
	private RefundRepository refundRepository;
	@Mock
	private PaymentRepository paymentRepository;
	@Mock
	private RefundService refundService;
	@Mock
	private PaymentGatewayPort paymentGatewayPort;
	@Mock
	private PgAuthFailureAlert pgAuthFailureAlert;

	private RecheckReviewedRefundUseCase useCase;

	@BeforeEach
	void setUp() {
		RefundPostProcessPolicy policy = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), 100);
		useCase = new RecheckReviewedRefundUseCase(refundRepository, paymentRepository, refundService,
			paymentGatewayPort, pgAuthFailureAlert, policy, new ContentionRetry(), new MovableClock(NOW));
	}

	@DisplayName("기준 시각에서 10분이 지난 환불을 고르고, 집은 뒤 조회해 집기의 근거로 반영한다")
	@Test
	void recheck_claimsLooksUpAndAppliesWithClaimBasis() {
		givenTargets(1);
		Refund claimed = givenClaimed(1L);
		PgRefundLookup found = PgRefundLookup.none(0L);
		givenLookup(new PgRefundLookupResult(found, null, false, false));

		useCase.recheck();

		then(refundRepository).should().findRecheckTargets(NOW.minusMinutes(10));
		then(refundService).should().applyRecheck(1L, claimed.basis(), found);
		then(pgAuthFailureAlert).should().onAuthPassed();
	}

	@DisplayName("다른 흐름이 먼저 집어 낙관 락에 지면 조회하지 않고 다음 건으로 간다")
	@Test
	void recheck_whenClaimLoses_skipsLookup() {
		givenTargets(2);
		given(refundService.claimForRecheck(eq(1L), any(), any()))
			.willThrow(new PaymentException(PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED));
		given(refundService.claimForRecheck(eq(2L), any(), any())).willReturn(Optional.empty());

		useCase.recheck();

		then(paymentGatewayPort).shouldHaveNoInteractions();
		then(refundService).should().claimForRecheck(eq(2L), any(), any());
	}

	@DisplayName("반영이 낙관 락에 지면 세 번까지 다시 하고, 다 지면 그대로 두고 끝낸다")
	@Test
	void recheck_whenApplyKeepsLosing_retriesThreeTimes() {
		givenTargets(1);
		givenClaimed(1L);
		givenLookup(new PgRefundLookupResult(PgRefundLookup.none(0L), null, false, false));
		given(refundService.applyRecheck(anyLong(), any(), any()))
			.willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED));

		assertThatCode(useCase::recheck).doesNotThrowAnyException();

		then(refundService).should(times(3)).applyRecheck(anyLong(), any(), any());
	}

	@DisplayName("한 건이 예외로 끝나도 다음 건을 집는다")
	@Test
	void recheck_whenOneFails_rechecksNext() {
		givenTargets(2);
		given(refundService.claimForRecheck(eq(1L), any(), any())).willThrow(new IllegalStateException("깨짐"));
		given(refundService.claimForRecheck(eq(2L), any(), any())).willReturn(Optional.empty());

		assertThatCode(useCase::recheck).doesNotThrowAnyException();

		then(refundService).should().claimForRecheck(eq(2L), any(), any());
	}

	@DisplayName("조회가 인증 실패를 받으면 알리고, 반영하지 않으며 그 차례의 나머지를 부르지 않는다")
	@Test
	void recheck_whenLookupAuthFails_alertsAndStopsRound() {
		givenTargets(2);
		givenClaimed(1L);
		givenLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "UNAUTHORIZED_KEY", true, false));

		useCase.recheck();

		then(pgAuthFailureAlert).should().onAuthFailure("UNAUTHORIZED_KEY");
		then(refundService).should(never()).applyRecheck(anyLong(), any(), any());
		then(refundService).should(never()).claimForRecheck(eq(2L), any(), any());
	}

	private void givenTargets(int count) {
		List<RefundTarget> targets = LongStream.rangeClosed(1, count)
			.mapToObj(id -> new RefundTarget(id, RefundStatus.MANUAL_REVIEW, 0, 3, NOW.minusMinutes(20)))
			.toList();
		given(refundRepository.findRecheckTargets(any())).willReturn(targets);
	}

	private Refund givenClaimed(Long refundId) {
		Refund refund = Refund.open(10L, null, "RF-" + "0".repeat(31) + refundId, RefundRequester.SYSTEM,
			"system-key", 1_000, RefundReason.ORDER_CANCELED);
		ReflectionTestUtils.setField(refund, "id", refundId);
		given(refundService.claimForRecheck(eq(refundId), any(), any())).willReturn(Optional.of(refund));
		Payment payment = mock(Payment.class);
		lenient().when(payment.getPgPaymentKey()).thenReturn(PG_PAYMENT_KEY);
		given(paymentRepository.findById(10L)).willReturn(Optional.of(payment));
		return refund;
	}

	private void givenLookup(PgRefundLookupResult result) {
		given(paymentGatewayPort.findRefundCancel(eq(PG_PAYMENT_KEY), anyString(), anyLong(),
			eq(PgCallSource.BATCH))).willReturn(result);
	}
}
