package com.commerce.payment.domain.policy;

import com.commerce.payment.domain.PaymentCloseCode;

/**
 * 드러난 승인을 그 시도에 어떻게 확정하나.
 *
 * @param type      확정의 갈래
 * @param closeCode 받아들이지 않음일 때만 있다. 그 종결 코드가 환불 사유가 된다
 */
public record ApprovalDecision(Type type, PaymentCloseCode closeCode) {

	private static final ApprovalDecision NO_CHANGE = new ApprovalDecision(Type.NO_CHANGE, null);
	private static final ApprovalDecision COMPLETE = new ApprovalDecision(Type.COMPLETE, null);

	public enum Type {
		/** 시도·주문·환불을 바꾸지 않는다 */
		NO_CHANGE,
		/** 시도를 완료로, 주문을 결제 완료로 바꾼다 */
		COMPLETE,
		/** 시도를 받아들이지 않음으로 끝내고 환불을 접수한다 */
		REJECT
	}

	public static ApprovalDecision noChange() {
		return NO_CHANGE;
	}

	public static ApprovalDecision complete() {
		return COMPLETE;
	}

	public static ApprovalDecision reject(PaymentCloseCode closeCode) {
		return new ApprovalDecision(Type.REJECT, closeCode);
	}
}
