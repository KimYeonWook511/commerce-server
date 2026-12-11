package com.commerce.payment.domain;

/** 환불을 보낼 때 결제사 멱등 키를 그대로 쓸지 시도 번호를 올린 새 키로 바꿀지 */
public enum RefundSendKey {

	/** 앞 시도의 키. 결제사가 그 요청을 처리했는지 모를 때 같은 키여야 돈이 두 번 나가지 않는다 */
	SAME,
	/** 시도 번호를 올린 새 키. 결제사가 앞 요청을 처리하지 않았고 조회에도 이 환불의 취소가 없을 때만 쓴다 */
	NEW
}
