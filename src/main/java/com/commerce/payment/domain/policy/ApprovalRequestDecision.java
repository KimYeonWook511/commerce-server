package com.commerce.payment.domain.policy;

/** 승인 요청을 받았을 때의 판정 */
public enum ApprovalRequestDecision {

	/** 시도가 결제 대기도 중단도 아니다. 지금 상태를 돌려준다 */
	CURRENT_STATE,
	/** 주문을 더는 결제할 수 없다 */
	NOT_PAYABLE,
	/** 시도가 중단됐다 */
	ATTEMPT_CLOSED,
	/** 결제사 승인 요청으로 나아간다 */
	PROCEED
}
