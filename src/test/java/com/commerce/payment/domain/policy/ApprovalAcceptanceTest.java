package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgMethod;

class ApprovalAcceptanceTest {

	private static final long ORDER_AMOUNT = 10_000;

	private static PgApproval approval(long amount, PgMethod method) {
		return PgApproval.of("PAY-1", "tgen_1", amount, method, "tx-1");
	}

	@DisplayName("완료·받아들이지 않음인 시도는 어긋난 승인이 와도 변경 없음이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"SUCCEEDED", "REJECTED"})
	void decide_whenAttemptSettled_returnsNoChange(PaymentStatus status) {
		ApprovalDecision decision = ApprovalAcceptance.decide(status, false, ORDER_AMOUNT,
			approval(ORDER_AMOUNT + 1, PgMethod.OTHER));

		assertThat(decision).isEqualTo(ApprovalDecision.noChange());
	}

	@DisplayName("승인 금액이 주문 금액과 다르면 다른 이유보다 먼저 금액 다름으로 받아들이지 않는다")
	@Test
	void decide_whenAmountDiffers_rejectsWithAmountMismatchFirst() {
		ApprovalDecision decision = ApprovalAcceptance.decide(PaymentStatus.FAILED, false, ORDER_AMOUNT,
			approval(ORDER_AMOUNT - 1, PgMethod.OTHER));

		assertThat(decision).isEqualTo(ApprovalDecision.reject(PaymentCloseCode.AMOUNT_MISMATCH));
	}

	@DisplayName("결제수단이 카드나 간편결제가 아니면 시도·주문 조건보다 먼저 결제수단으로 받아들이지 않는다")
	@Test
	void decide_whenMethodNotAllowed_rejectsWithMethodNotAllowedBeforeAttemptAndOrder() {
		ApprovalDecision decision = ApprovalAcceptance.decide(PaymentStatus.EXPIRED, false, ORDER_AMOUNT,
			approval(ORDER_AMOUNT, PgMethod.OTHER));

		assertThat(decision).isEqualTo(ApprovalDecision.reject(PaymentCloseCode.METHOD_NOT_ALLOWED));
	}

	@DisplayName("결제 대기·실패·중단인 시도는 주문 조건보다 먼저 시도 조건으로 받아들이지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"READY", "FAILED", "EXPIRED"})
	void decide_whenAttemptNotPending_rejectsWithAttemptNotPending(PaymentStatus status) {
		ApprovalDecision decision = ApprovalAcceptance.decide(status, false, ORDER_AMOUNT,
			approval(ORDER_AMOUNT, PgMethod.CARD));

		assertThat(decision).isEqualTo(ApprovalDecision.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING));
	}

	@DisplayName("확인 중인 시도라도 주문이 결제 전이 아니면 주문 조건으로 받아들이지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void decide_whenOrderNotInit_rejectsWithOrderNotInit(PaymentStatus status) {
		ApprovalDecision decision = ApprovalAcceptance.decide(status, false, ORDER_AMOUNT,
			approval(ORDER_AMOUNT, PgMethod.CARD));

		assertThat(decision).isEqualTo(ApprovalDecision.reject(PaymentCloseCode.ORDER_NOT_INIT));
	}

	@DisplayName("확인 중인 시도에 결제 전 주문 금액과 같은 카드·간편결제 승인이면 완료다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void decide_whenAllConditionsHold_completes(PaymentStatus status) {
		assertThat(ApprovalAcceptance.decide(status, true, ORDER_AMOUNT, approval(ORDER_AMOUNT, PgMethod.CARD)))
			.isEqualTo(ApprovalDecision.complete());
		assertThat(ApprovalAcceptance.decide(status, true, ORDER_AMOUNT, approval(ORDER_AMOUNT, PgMethod.EASY_PAY)))
			.isEqualTo(ApprovalDecision.complete());
	}

	@DisplayName("int 상한을 넘는 주문 금액은 같은 승인 금액이면 완료이고 정확히 2의 32제곱 큰 승인 금액이면 금액 다름이다")
	@Test
	void decide_whenOrderAmountExceedsInt_comparesFullAmount() {
		long orderAmount = 2_970_000_000L;

		assertThat(ApprovalAcceptance.decide(PaymentStatus.IN_PROGRESS, true, orderAmount,
			approval(orderAmount, PgMethod.CARD)))
			.isEqualTo(ApprovalDecision.complete());
		assertThat(ApprovalAcceptance.decide(PaymentStatus.IN_PROGRESS, true, orderAmount,
			approval(orderAmount + (1L << 32), PgMethod.CARD)))
			.isEqualTo(ApprovalDecision.reject(PaymentCloseCode.AMOUNT_MISMATCH));
	}
}
