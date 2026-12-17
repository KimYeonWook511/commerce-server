package com.commerce.payment.application.dto;

import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.RefundStatus;

/**
 * 운영자 환불의 결과. 완료되지 않았어도 오류가 아니라 이 값으로 답한다.
 *
 * @param reviewReason 운영자 환불 대상인 이유. 완료됐으면 null로 내보낸다
 * @param rejectReason 이유가 결제사 거절이고 결제사가 거절 이유를 알려 줬을 때만 있다. 없어도 null로 내보낸다
 */
public record RefundRetryResult(
	Long refundId,
	Status refundStatus,
	RefundReviewReason reviewReason,
	String rejectReason
) {

	/** 운영자 환불 응답이 말하는 환불 상태. 운영자 환불 대상도 진행 중이다 */
	public enum Status {
		PENDING,
		SUCCEEDED;

		static Status from(RefundStatus status) {
			return status == RefundStatus.SUCCEEDED ? SUCCEEDED : PENDING;
		}
	}

	public static RefundRetryResult from(Refund refund) {
		return new RefundRetryResult(refund.getId(), Status.from(refund.getStatus()), refund.reviewReason(),
			refund.rejectReason());
	}
}
