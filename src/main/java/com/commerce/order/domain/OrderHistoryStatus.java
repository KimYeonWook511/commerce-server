package com.commerce.order.domain;

import java.util.Optional;

/**
 * 주문 내역 구분. 마지막 결제 시도가 아니라 그 주문의 모든 결제 시도와 주문 상태로 정한다. 결제 시도 엔티티를 받지
 * 않고 결제 쪽이 읽어 준 사실만 받는다.
 */
public enum OrderHistoryStatus {

	/** 확인 중 */
	PENDING,
	/** 결제 완료 */
	PAID,
	/** 전부 취소 */
	CANCELED,
	/** 결제 불성립 */
	REJECTED;

	/**
	 * 아래 순서로 따져 처음 걸리는 구분이다. 앞 줄이 뒤 줄을 가리므로 순서를 바꾸면 구분이 바뀐다.
	 *
	 * @return 어느 구분에도 들지 않으면 비어 있다. 그 주문은 주문 내역에 보이지 않는다
	 */
	public static Optional<OrderHistoryStatus> of(
		OrderStatus orderStatus,
		boolean hasPendingAttempt,
		boolean hasSucceededAttempt,
		boolean hasRejectedAttempt
	) {
		if (hasPendingAttempt) {
			return Optional.of(PENDING);
		}
		if (orderStatus == OrderStatus.PAID) {
			return Optional.of(PAID);
		}
		if (hasSucceededAttempt && orderStatus == OrderStatus.CANCELED) {
			return Optional.of(CANCELED);
		}
		if (hasRejectedAttempt) {
			return Optional.of(REJECTED);
		}
		return Optional.empty();
	}
}
