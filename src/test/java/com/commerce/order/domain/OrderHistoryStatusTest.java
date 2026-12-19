package com.commerce.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class OrderHistoryStatusTest {

	@DisplayName("확인 중인 시도가 있으면 주문 상태와 다른 시도에 상관없이 확인 중이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OrderStatus.class)
	void of_whenPendingAttempt_isPending(OrderStatus orderStatus) {
		assertThat(OrderHistoryStatus.of(orderStatus, true, true, true)).contains(OrderHistoryStatus.PENDING);
		assertThat(OrderHistoryStatus.of(orderStatus, true, false, false)).contains(OrderHistoryStatus.PENDING);
	}

	@DisplayName("확인 중인 시도가 없으면 주문 상태와 완료·받아들이지 않음 시도로 표의 위에서부터 처음 걸리는 구분이다")
	@ParameterizedTest(name = "주문 {0}, 완료 {1}, 받아들이지 않음 {2} → {3}")
	@CsvSource(nullValues = "NONE", value = {
		"PAID, true, false, PAID",
		"PAID, true, true, PAID",
		"CANCELED, true, false, CANCELED",
		"CANCELED, true, true, CANCELED",
		"INIT, false, true, REJECTED",
		"CANCELED, false, true, REJECTED",
		"INIT, false, false, NONE",
		"CANCELED, false, false, NONE",
		"INIT, true, false, NONE"
	})
	void of_withoutPendingAttempt_followsTableOrder(
		OrderStatus orderStatus,
		boolean hasSucceededAttempt,
		boolean hasRejectedAttempt,
		OrderHistoryStatus expected
	) {
		assertThat(OrderHistoryStatus.of(orderStatus, false, hasSucceededAttempt, hasRejectedAttempt))
			.isEqualTo(Optional.ofNullable(expected));
	}
}
