package com.commerce.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderRefundSummaryTest {

	@DisplayName("합칠 환불이 없으면 환불 요약이 없다")
	@Test
	void of_whenNoRefund_isEmpty() {
		assertThat(OrderRefundSummary.of(0, 0, false)).isEmpty();
	}

	@DisplayName("합친 환불 가운데 완료되지 않은 것이 있으면 진행 중이다")
	@Test
	void of_whenAnyRefundIncomplete_isPending() {
		assertThat(OrderRefundSummary.of(8_000, 2, true))
			.contains(new OrderRefundSummary(8_000, OrderRefundSummary.Status.PENDING));
	}

	@DisplayName("합친 환불이 모두 완료됐으면 완료다")
	@Test
	void of_whenAllRefundsCompleted_isSucceeded() {
		assertThat(OrderRefundSummary.of(8_000, 2, false))
			.contains(new OrderRefundSummary(8_000, OrderRefundSummary.Status.SUCCEEDED));
	}
}
