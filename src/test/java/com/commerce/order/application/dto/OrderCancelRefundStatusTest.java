package com.commerce.order.application.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.commerce.payment.domain.RefundStatus;

class OrderCancelRefundStatusTest {

	@DisplayName("완료가 아닌 환불 상태는 모두 진행 중으로 접힌다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
	void from_whenNotSucceeded_returnsPending(RefundStatus status) {
		assertThat(OrderCancelRefundStatus.from(status)).isEqualTo(OrderCancelRefundStatus.PENDING);
	}

	@DisplayName("완료된 환불은 완료로 보인다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundStatus.class, names = "SUCCEEDED")
	void from_whenSucceeded_returnsSucceeded(RefundStatus status) {
		assertThat(OrderCancelRefundStatus.from(status)).isEqualTo(OrderCancelRefundStatus.SUCCEEDED);
	}
}
