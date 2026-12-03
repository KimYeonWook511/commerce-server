package com.commerce.order.application.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.commerce.payment.domain.VisibleState;

class OrderPaymentStatusTest {

	@DisplayName("결제 시도의 바깥에 보이는 상태를 같은 이름의 값으로 옮긴다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(VisibleState.Status.class)
	void from_keepsVisibleState(VisibleState.Status status) {
		assertThat(OrderPaymentStatus.from(status).name()).isEqualTo(status.name());
	}
}
