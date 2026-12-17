package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RefundReviewCodeTest {

	@DisplayName("결제사가 취소될 수 없다고 답한 세 까닭만 결제사 거절이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundReviewCode.class,
		names = {"CANCEL_DEADLINE_EXPIRED", "CANCEL_NOT_ALLOWED", "PG_REFUND_REJECTED"})
	void reason_whenPgSaidNotCancelable_isPgRejected(RefundReviewCode reviewCode) {
		assertThat(reviewCode.reason()).isEqualTo(RefundReviewReason.PG_REJECTED);
	}

	@DisplayName("그 밖의 까닭은 모두 완료되지 않음이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundReviewCode.class,
		names = {"CANCEL_DEADLINE_EXPIRED", "CANCEL_NOT_ALLOWED", "PG_REFUND_REJECTED"},
		mode = EnumSource.Mode.EXCLUDE)
	void reason_whenOtherCode_isNotCompleted(RefundReviewCode reviewCode) {
		assertThat(reviewCode.reason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
	}
}
