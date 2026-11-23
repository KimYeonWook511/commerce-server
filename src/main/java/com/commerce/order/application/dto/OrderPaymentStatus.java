package com.commerce.order.application.dto;

import com.commerce.payment.domain.PaymentStatus;

/**
 * 주문 조회가 내보내는 결제 상태. 웹과 맞춘 결제 계약의 값을 쓰며, 회원이 할 일이 같은 승인 대기와 결과
 * 불명은 {@link #PENDING} 하나로 접는다.
 */
public enum OrderPaymentStatus {

	READY,
	PENDING,
	SUCCEEDED,
	FAILED,
	REJECTED,
	EXPIRED;

	public static OrderPaymentStatus from(PaymentStatus status) {
		return switch (status) {
			case READY -> READY;
			case IN_PROGRESS, UNKNOWN -> PENDING;
			case SUCCEEDED -> SUCCEEDED;
			case FAILED -> OrderPaymentStatus.FAILED;
			case REJECTED -> REJECTED;
			case EXPIRED -> EXPIRED;
		};
	}
}
