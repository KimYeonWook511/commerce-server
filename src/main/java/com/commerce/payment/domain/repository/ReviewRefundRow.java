package com.commerce.payment.domain.repository;

import java.time.LocalDateTime;

import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;

/**
 * 운영자 환불 대상 목록의 한 줄. 구매자를 가리키는 값은 담지 않는다.
 *
 * @param refundId      환불 번호
 * @param orderId       환불한 결제 시도의 주문 번호
 * @param paymentNumber 환불한 결제 시도의 결제 번호. 결제사에 문의할 때 쓴다
 * @param amount        환불 금액
 * @param openedAt      환불이 열린 때
 * @param reviewCode    운영자 환불 대상으로 남아 있는 까닭
 * @param rejectReason  환불 거절 사유
 */
public record ReviewRefundRow(
	Long refundId,
	Long orderId,
	String paymentNumber,
	long amount,
	LocalDateTime openedAt,
	RefundReviewCode reviewCode,
	String rejectReason
) {

	/** 운영자 환불 대상인 이유. 까닭에서 정해진다 */
	public RefundReviewReason reviewReason() {
		return reviewCode == null ? null : reviewCode.reason();
	}
}
