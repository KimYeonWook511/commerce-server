package com.commerce.payment.domain.policy;

import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgMethod;

/**
 * 드러난 승인을 그 시도가 받아들일 수 있는지 정한다. 승인 요청과 대사가 이 한 자리를 함께 쓴다.
 *
 * <p>같은 주문에 다른 완료가 없는지는 따로 보지 않는다. 활성 시도가 주문마다 하나라 다른 완료가 있으면
 * 이 시도는 확인 중일 수 없어 {@link PaymentCloseCode#ATTEMPT_NOT_PENDING}에 먼저 걸린다.
 */
public final class ApprovalAcceptance {

	private ApprovalAcceptance() {
	}

	/**
	 * 완료·받아들이지 않음인 시도면 변경 없음이다. 그 밖에는 받아들이지 않는 이유를 아래 순서로 보고
	 * 처음 걸린 것으로 받아들이지 않는다. 걸린 것이 없으면 완료다.
	 *
	 * @param attemptStatus 그 시도의 상태
	 * @param orderInit     주문이 결제 전인가
	 * @param orderAmount   주문 금액
	 * @param approval      드러난 승인
	 */
	public static ApprovalDecision decide(
		PaymentStatus attemptStatus,
		boolean orderInit,
		long orderAmount,
		PgApproval approval
	) {
		if (attemptStatus == PaymentStatus.SUCCEEDED || attemptStatus == PaymentStatus.REJECTED) {
			return ApprovalDecision.noChange();
		}
		if (approval.approvedAmount() != orderAmount) {
			return ApprovalDecision.reject(PaymentCloseCode.AMOUNT_MISMATCH);
		}
		if (approval.method() != PgMethod.CARD && approval.method() != PgMethod.EASY_PAY) {
			return ApprovalDecision.reject(PaymentCloseCode.METHOD_NOT_ALLOWED);
		}
		if (!attemptStatus.isPending()) {
			return ApprovalDecision.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING);
		}
		if (!orderInit) {
			return ApprovalDecision.reject(PaymentCloseCode.ORDER_NOT_INIT);
		}
		return ApprovalDecision.complete();
	}
}
