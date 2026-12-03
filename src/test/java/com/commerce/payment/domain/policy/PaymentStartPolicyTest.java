package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;

class PaymentStartPolicyTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	@DisplayName("결제된 주문은 확인 중인 시도가 있거나 결제할 수 없어도 이미 결제됨이다")
	@Test
	void decide_whenOrderPaid_returnsAlreadyPaid() {
		assertThat(PaymentStartPolicy.decide(true, Optional.of(inProgress()), true))
			.isEqualTo(PaymentStartDecision.ALREADY_PAID);
	}

	@DisplayName("확인 중인 시도가 있으면 결제할 수 없는 주문이어도 결과 대기다")
	@Test
	void decide_whenAttemptInProgress_returnsResultPending() {
		assertThat(PaymentStartPolicy.decide(false, Optional.of(inProgress()), true))
			.isEqualTo(PaymentStartDecision.RESULT_PENDING);
	}

	@DisplayName("결과를 모르는 시도도 확인 중이라 결과 대기다")
	@Test
	void decide_whenAttemptUnknown_returnsResultPending() {
		Payment unknown = inProgress();
		unknown.markUnknown(false, null);

		assertThat(PaymentStartPolicy.decide(false, Optional.of(unknown), false))
			.isEqualTo(PaymentStartDecision.RESULT_PENDING);
	}

	@DisplayName("결제 대기만 있는 결제할 수 없는 주문은 결제 불가다")
	@Test
	void decide_whenUnpayableWithReadyAttempt_returnsNotPayable() {
		assertThat(PaymentStartPolicy.decide(false, Optional.of(ready()), true))
			.isEqualTo(PaymentStartDecision.NOT_PAYABLE);
	}

	@DisplayName("결제 대기가 있거나 활성 시도가 없는 결제할 수 있는 주문은 새 시도다")
	@Test
	void decide_whenPayable_returnsNewAttempt() {
		assertThat(PaymentStartPolicy.decide(false, Optional.of(ready()), false))
			.isEqualTo(PaymentStartDecision.NEW_ATTEMPT);
		assertThat(PaymentStartPolicy.decide(false, Optional.empty(), false))
			.isEqualTo(PaymentStartDecision.NEW_ATTEMPT);
	}

	private Payment ready() {
		return Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, "PK-1", "IDEM-1", 10_000);
	}

	private Payment inProgress() {
		Payment payment = ready();
		payment.markInProgress("pg-1", NOW);
		return payment;
	}
}
