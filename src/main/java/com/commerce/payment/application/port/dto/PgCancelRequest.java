package com.commerce.payment.application.port.dto;

import com.commerce.payment.domain.RefundReason;

/**
 * 환불 하나를 결제사 취소로 보내는 요청. 전액 취소여도 금액을 싣는다.
 *
 * @param pgPaymentKey     결제사가 발급한 결제 키
 * @param refundKey        환불 키. 결제사 취소 내역에서 이 환불의 취소를 가르는 표시가 된다
 * @param pgIdempotencyKey 결제사 멱등 키. 환불 키에서 파생한 값이어야 한다
 * @param reason           환불 사유
 * @param amount           환불 금액
 * @param refundableAmount 잔액 확인 값. 결제사가 가진 잔액과 다르면 결제사가 취소하지 않는다. 없으면 싣지 않는다
 */
public record PgCancelRequest(
	String pgPaymentKey,
	String refundKey,
	String pgIdempotencyKey,
	RefundReason reason,
	long amount,
	Long refundableAmount
) {

	/**
	 * @throws IllegalArgumentException 결제사 멱등 키가 환불 키에서 파생하지 않았을 때. 그대로 보내면 결제사 취소
	 *                                  내역에서 이 환불의 취소를 가르지 못한다
	 */
	public PgCancelRequest {
		if (refundKey == null || pgIdempotencyKey == null || !pgIdempotencyKey.startsWith(refundKey + "-")) {
			throw new IllegalArgumentException(
				"결제사 멱등 키가 환불 키에서 파생하지 않았다 refundKey=" + refundKey + " pgIdempotencyKey=" + pgIdempotencyKey);
		}
	}
}
