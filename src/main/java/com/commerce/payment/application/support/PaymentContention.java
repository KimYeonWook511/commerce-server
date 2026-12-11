package com.commerce.payment.application.support;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CustomException;
import com.commerce.payment.domain.exception.DuplicatePaymentAttemptException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

/**
 * 회원 결제 요청이 {@link com.commerce.common.retry.ContentionRetry}에 넘기는 규칙.
 *
 * <p>경합에 졌다는 것은 유일 제약 위반, 낙관 락 충돌, 새로 읽은 행에서 할 수 없는 전이뿐이다. 다 지면
 * 서버 오류다. 낙관 락 충돌을 그대로 던지면 계약에 없는 409가 된다.
 */
public final class PaymentContention {

	private PaymentContention() {
	}

	public static boolean isLoss(RuntimeException ex) {
		if (ex instanceof DuplicatePaymentAttemptException) {
			return true;
		}
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
	}

	public static RuntimeException exhausted(RuntimeException lastLoss) {
		return new CustomException(CommonErrorCode.INTERNAL_ERROR, lastLoss);
	}
}
