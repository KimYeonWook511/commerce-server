package com.commerce.order.application.dto;

/**
 * 주문 조회가 내보내는 환불 진행 상태. 웹과 맞춘 환불 계약의 값을 쓴다. 사람이 이어받아야 하는 환불도
 * 회원이 할 일이 없어 진행 중으로 내보낸다.
 */
public enum OrderRefundStatus {

	/** 돌려주기로 한 금액이 아직 다 돌아가지 않았다 */
	PENDING,
	/** 돌려주기로 한 금액이 다 돌아갔다 */
	SUCCEEDED
}
