package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgMethod;

class ApprovalResendPolicyTest {

	private static final String PAYMENT_NUMBER = "PAY-1";
	private static final long AMOUNT = 10_000;
	private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final LocalDateTime WITHIN = REQUESTED_AT.plusMinutes(1);
	private static final PgLookupAnswer AWAITING = PgLookupAnswer.awaitingApproval(PAYMENT_NUMBER, AMOUNT, null);

	@DisplayName("확인 중인 시도가 이 결제 번호의 승인 전 답을 받았고 승인 요청부터 10분 안이면 다시 보낸다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void allows_whenPendingAndAwaitingApproval_isTrue(PaymentStatus status) {
		assertThat(ApprovalResendPolicy.allows(attemptIn(status), AWAITING, WITHIN)).isTrue();
	}

	@DisplayName("확인 중이 아닌 시도에는 다시 보내지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
	void allows_whenNotPending_isFalse(PaymentStatus status) {
		assertThat(ApprovalResendPolicy.allows(attemptIn(status), AWAITING, WITHIN)).isFalse();
	}

	@DisplayName("승인 요청부터 정확히 10분이면 다시 보내고 그보다 지나면 보내지 않는다")
	@Test
	void allows_atTenMinutes_isTheLastMoment() {
		Payment attempt = attemptIn(PaymentStatus.UNKNOWN);
		LocalDateTime tenMinutes = REQUESTED_AT.plusMinutes(10);

		assertThat(ApprovalResendPolicy.allows(attempt, AWAITING, tenMinutes)).isTrue();
		assertThat(ApprovalResendPolicy.allows(attempt, AWAITING, tenMinutes.plusNanos(1))).isFalse();
	}

	@DisplayName("승인 전이 아닌 답에는 다시 보내지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("otherAnswers")
	void allows_whenAnswerIsNotAwaitingApproval_isFalse(PgLookupAnswer answer) {
		assertThat(ApprovalResendPolicy.allows(attemptIn(PaymentStatus.UNKNOWN), answer, WITHIN)).isFalse();
	}

	private static Stream<PgLookupAnswer> otherAnswers() {
		return Stream.of(
			PgLookupAnswer.approved(approval(), null, false),
			PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, null),
			PgLookupAnswer.notFinished(PAYMENT_NUMBER, AMOUNT, null),
			PgLookupAnswer.notFound(),
			PgLookupAnswer.unanswered());
	}

	@DisplayName("다른 결제 번호의 승인 전 답에는 다시 보내지 않는다")
	@Test
	void allows_whenAnswerIsForOtherPaymentNumber_isFalse() {
		PgLookupAnswer other = PgLookupAnswer.awaitingApproval("PAY-OTHER", AMOUNT, null);

		assertThat(ApprovalResendPolicy.allows(attemptIn(PaymentStatus.UNKNOWN), other, WITHIN)).isFalse();
	}

	@DisplayName("금액이 다른 승인 전 답은 이유 없는 거절을 받은 시도에는 실패로 끝낼 답이라 보내지 않고, 그렇지 않은 시도에는 보낸다")
	@Test
	void allows_whenAmountDiffers_dependsOnWhetherAnswerFailsAttempt() {
		PgLookupAnswer differentAmount = PgLookupAnswer.awaitingApproval(PAYMENT_NUMBER, AMOUNT + 1_000, null);
		Payment rejectedWithoutReason = attemptIn(PaymentStatus.IN_PROGRESS);
		rejectedWithoutReason.markUnknown(true, null);

		assertThat(ApprovalResendPolicy.allows(rejectedWithoutReason, differentAmount, WITHIN)).isFalse();
		assertThat(ApprovalResendPolicy.allows(attemptIn(PaymentStatus.UNKNOWN), differentAmount, WITHIN)).isTrue();
	}

	private static PgApproval approval() {
		return PgApproval.of(PAYMENT_NUMBER, "tgen_1", AMOUNT, PgMethod.CARD, "tx-1");
	}

	private static Payment attemptIn(PaymentStatus status) {
		Payment payment = Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", AMOUNT);
		if (status == PaymentStatus.READY) {
			return payment;
		}
		if (status == PaymentStatus.EXPIRED) {
			payment.expire(PaymentCloseCode.SUPERSEDED);
			return payment;
		}
		payment.markInProgress("tgen_1", REQUESTED_AT);
		switch (status) {
			case UNKNOWN -> payment.markUnknown(false, null);
			case SUCCEEDED -> payment.succeed(approval());
			case FAILED -> payment.decline("거절");
			case REJECTED -> payment.reject(PaymentCloseCode.AMOUNT_MISMATCH, approval());
			default -> {
			}
		}
		return payment;
	}
}
