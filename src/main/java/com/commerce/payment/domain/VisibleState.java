package com.commerce.payment.domain;

/**
 * 응답과 조회에 싣는 결제 시도의 상태.
 *
 * @param status        바깥에 보이는 상태
 * @param failureReason 실패에 거절 사유가 있을 때만 있다
 * @param refundAmount  받아들이지 않음일 때만 있다. 접수한 환불 금액이다
 */
public record VisibleState(
	Status status,
	String failureReason,
	Integer refundAmount
) {

	public enum Status {
		READY,
		/** 확인 중. 승인 요청 뒤 결과를 기다리거나 모르는 것을 가르지 않는다 */
		PENDING,
		SUCCEEDED,
		FAILED,
		REJECTED,
		EXPIRED
	}
}
