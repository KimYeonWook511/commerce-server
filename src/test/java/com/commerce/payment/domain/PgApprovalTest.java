package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PgApprovalTest {

	@DisplayName("승인 금액이 1 이상이고 결제 번호·결제 키가 있으면 승인이 된다")
	@Test
	void of_whenValuesAreValid_createsApproval() {
		PgApproval approval = PgApproval.of("PAY-1", "tgen_1", 1L, PgMethod.EASY_PAY, "tx-1");

		assertThat(approval.paymentNumber()).isEqualTo("PAY-1");
		assertThat(approval.pgPaymentKey()).isEqualTo("tgen_1");
		assertThat(approval.approvedAmount()).isEqualTo(1);
		assertThat(approval.method()).isEqualTo(PgMethod.EASY_PAY);
		assertThat(approval.pgTransactionId()).isEqualTo("tx-1");
	}

	@DisplayName("승인 금액이 0 이하이거나 없으면 승인으로 받지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(longs = {0, -1})
	void of_whenAmountIsNotPositive_throws(long amount) {
		assertThatThrownBy(() -> PgApproval.of("PAY-1", "tgen_1", amount, PgMethod.CARD, "tx-1"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("승인 금액이 없으면 승인으로 받지 않는다")
	@Test
	void of_whenAmountIsMissing_throws() {
		assertThatThrownBy(() -> PgApproval.of("PAY-1", "tgen_1", null, PgMethod.CARD, "tx-1"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("결제 번호가 비면 승인으로 받지 않는다")
	@ParameterizedTest(name = "[{0}]")
	@NullAndEmptySource
	@ValueSource(strings = " ")
	void of_whenPaymentNumberIsBlank_throws(String paymentNumber) {
		assertThatThrownBy(() -> PgApproval.of(paymentNumber, "tgen_1", 1_000L, PgMethod.CARD, "tx-1"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("결제 키가 비면 승인으로 받지 않는다")
	@ParameterizedTest(name = "[{0}]")
	@NullAndEmptySource
	@ValueSource(strings = " ")
	void of_whenPgPaymentKeyIsBlank_throws(String pgPaymentKey) {
		assertThatThrownBy(() -> PgApproval.of("PAY-1", pgPaymentKey, 1_000L, PgMethod.CARD, "tx-1"))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
