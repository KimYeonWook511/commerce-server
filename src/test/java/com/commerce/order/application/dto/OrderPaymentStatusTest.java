package com.commerce.order.application.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.commerce.payment.domain.PaymentStatus;

class OrderPaymentStatusTest {

	@DisplayName("결제 상태를 결제 계약의 값으로 옮기고 승인 대기와 결과 불명은 PENDING으로 접는다")
	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({
		"READY, READY",
		"IN_PROGRESS, PENDING",
		"UNKNOWN, PENDING",
		"SUCCEEDED, SUCCEEDED",
		"FAILED, FAILED",
		"REJECTED, REJECTED",
		"EXPIRED, EXPIRED"
	})
	void from_foldsPaymentStatus(PaymentStatus paymentStatus, OrderPaymentStatus expected) {
		assertThat(OrderPaymentStatus.from(paymentStatus)).isEqualTo(expected);
	}
}
