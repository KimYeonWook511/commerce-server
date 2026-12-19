package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RefundStatusTest {

	@DisplayName("환불 완료는 SUCCEEDED뿐이고 운영자 환불 대상을 포함한 그 밖의 상태는 진행 중이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(RefundStatus.class)
	void isCompleted_onlyForSucceeded(RefundStatus status) {
		assertThat(status.isCompleted()).isEqualTo(status == RefundStatus.SUCCEEDED);
	}
}
