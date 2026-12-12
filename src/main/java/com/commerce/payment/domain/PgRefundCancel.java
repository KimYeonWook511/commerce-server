package com.commerce.payment.domain;

import java.time.OffsetDateTime;

/**
 * 결제사 취소 내역의 항목 하나를 결제사 표기 없이 옮긴 것. 어댑터가 이 환불의 결제사 취소로 가른 항목만 담긴다.
 *
 * @param refundKey      취소 사유에 실린 표시에서 읽은 환불 키
 * @param done           결제사가 그 취소를 끝냈나
 * @param amount         취소 금액
 * @param transactionKey 결제사가 그 취소에 발급한 거래 키. 없을 수 있다
 * @param canceledAt     결제사가 취소한 시각. 읽지 못하면 없다
 */
public record PgRefundCancel(
	String refundKey,
	boolean done,
	long amount,
	String transactionKey,
	OffsetDateTime canceledAt
) {
}
