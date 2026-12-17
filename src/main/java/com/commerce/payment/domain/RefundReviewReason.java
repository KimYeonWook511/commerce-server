package com.commerce.payment.domain;

/**
 * 운영자 환불 대상인 이유. 까닭({@link RefundReviewCode})에서 정해지고 따로 저장하지 않는다.
 */
public enum RefundReviewReason {

	/** 결제사에서 이 환불의 취소가 확인되지 않았다 */
	NOT_COMPLETED,
	/** 결제사가 이 결제는 취소될 수 없다고 답했다 */
	PG_REJECTED
}
