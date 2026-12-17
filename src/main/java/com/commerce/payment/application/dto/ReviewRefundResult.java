package com.commerce.payment.application.dto;

import java.time.LocalDateTime;

import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.repository.ReviewRefundRow;

/**
 * 운영자 환불 대상 목록의 한 줄.
 *
 * @param rejectReason 이유가 결제사 거절이고 결제사가 거절 이유를 알려 줬을 때만 있다. 없어도 null로 내보낸다
 */
public record ReviewRefundResult(
	Long refundId,
	Long orderId,
	String paymentNumber,
	long refundedAmount,
	LocalDateTime openedAt,
	RefundReviewReason reviewReason,
	String rejectReason
) {

	public static ReviewRefundResult from(ReviewRefundRow row) {
		return new ReviewRefundResult(row.refundId(), row.orderId(), row.paymentNumber(), row.amount(),
			row.openedAt(), row.reviewReason(), row.rejectReason());
	}
}
