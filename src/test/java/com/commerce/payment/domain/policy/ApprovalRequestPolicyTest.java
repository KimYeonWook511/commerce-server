package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;

class ApprovalRequestPolicyTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	@DisplayName("결제 대기도 중단도 아닌 시도는 결제할 수 없는 주문이어도 지금 상태를 돌려준다")
	@ParameterizedTest(name = "unpayable={0}")
	@ValueSource(booleans = {true, false})
	void decide_whenAttemptPastReady_returnsCurrentState(boolean orderUnpayable) {
		Payment inProgress = ready();
		inProgress.markInProgress("tgen_1", NOW);
		Payment failed = ready();
		failed.failBeforeCall(1, 10_000);

		assertThat(ApprovalRequestPolicy.decide(inProgress, orderUnpayable))
			.isEqualTo(ApprovalRequestDecision.CURRENT_STATE);
		assertThat(ApprovalRequestPolicy.decide(failed, orderUnpayable))
			.isEqualTo(ApprovalRequestDecision.CURRENT_STATE);
	}

	@DisplayName("결제할 수 없는 주문이면 시도가 중단이어도 결제 불가가 먼저다")
	@Test
	void decide_whenOrderUnpayable_returnsNotPayableBeforeAttemptClosed() {
		assertThat(ApprovalRequestPolicy.decide(ready(), true)).isEqualTo(ApprovalRequestDecision.NOT_PAYABLE);
		assertThat(ApprovalRequestPolicy.decide(expired(), true)).isEqualTo(ApprovalRequestDecision.NOT_PAYABLE);
	}

	@DisplayName("결제할 수 있는 주문의 중단된 시도는 끝난 시도다")
	@Test
	void decide_whenAttemptExpired_returnsAttemptClosed() {
		assertThat(ApprovalRequestPolicy.decide(expired(), false)).isEqualTo(ApprovalRequestDecision.ATTEMPT_CLOSED);
	}

	@DisplayName("결제할 수 있는 주문의 결제 대기는 승인 요청으로 나아간다")
	@Test
	void decide_whenReadyAndPayable_proceeds() {
		assertThat(ApprovalRequestPolicy.decide(ready(), false)).isEqualTo(ApprovalRequestDecision.PROCEED);
	}

	private Payment ready() {
		return Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, "PAY-1", "IDEM-1", 10_000);
	}

	private Payment expired() {
		Payment payment = ready();
		payment.expire(PaymentCloseCode.SUPERSEDED);
		return payment;
	}
}
