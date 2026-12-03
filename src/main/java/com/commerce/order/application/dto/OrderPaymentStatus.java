package com.commerce.order.application.dto;

import com.commerce.payment.domain.VisibleState;

/**
 * 주문 조회가 내보내는 결제 상태. 결제 응답·조회와 같은 바깥에 보이는 상태를 쓴다. 그래서 결제할 수 없는
 * 주문에 남은 결제 대기는 중단으로, 확인 중은 {@link #PENDING}으로 보인다.
 */
public enum OrderPaymentStatus {

	READY,
	PENDING,
	SUCCEEDED,
	FAILED,
	REJECTED,
	EXPIRED;

	public static OrderPaymentStatus from(VisibleState.Status status) {
		return switch (status) {
			case READY -> READY;
			case PENDING -> PENDING;
			case SUCCEEDED -> SUCCEEDED;
			case FAILED -> OrderPaymentStatus.FAILED;
			case REJECTED -> REJECTED;
			case EXPIRED -> EXPIRED;
		};
	}
}
