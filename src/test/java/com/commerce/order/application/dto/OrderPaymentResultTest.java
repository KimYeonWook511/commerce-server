package com.commerce.order.application.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.commerce.order.application.port.dto.OrderPaymentSummary;

class OrderPaymentResultTest {

	@DisplayName("열린 환불이 없으면 환불 상태를 비워 둔다")
	@Test
	void from_whenNoRefundOpened_leavesRefundStatusNull() {
		OrderPaymentResult result = OrderPaymentResult.from(summary(0, 0));

		assertThat(result.refundStatus()).isNull();
	}

	@DisplayName("돌려주기로 한 금액이 다 돌아가지 않았으면 환불 상태는 PENDING이다")
	@Test
	void from_whenRefundPartlySucceeded_returnsPending() {
		OrderPaymentResult result = OrderPaymentResult.from(summary(10_000, 3_000));

		assertThat(result.refundStatus()).isEqualTo(OrderRefundStatus.PENDING);
		assertThat(result.refundSucceededAmount()).isEqualTo(3_000);
	}

	@DisplayName("돌려주기로 한 금액이 다 돌아갔으면 환불 상태는 SUCCEEDED다")
	@Test
	void from_whenRefundFullySucceeded_returnsSucceeded() {
		OrderPaymentResult result = OrderPaymentResult.from(summary(3_000, 3_000));

		assertThat(result.refundStatus()).isEqualTo(OrderRefundStatus.SUCCEEDED);
	}

	private static OrderPaymentSummary summary(int refundOpenedAmount, int refundSucceededAmount) {
		return new OrderPaymentSummary(1L, OrderPaymentStatus.SUCCEEDED, 10_000, refundOpenedAmount, refundSucceededAmount);
	}
}
