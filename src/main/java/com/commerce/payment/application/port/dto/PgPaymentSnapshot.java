package com.commerce.payment.application.port.dto;

import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgMethod;

/**
 * 결제사 답에 실린 결제 하나를 우리 값으로 옮긴 것.
 *
 * <p>승인으로 나뉜 답에서는 다섯 값이 모두 있고 금액은 1 이상이다. 승인되지 않은 결제를 담은 조회 답에서는
 * 결제 번호만 있음이 보장되고 나머지는 비어 있을 수 있다.
 *
 * @param paymentNumber   결제사 답의 우리 결제 번호
 * @param pgPaymentKey    결제사가 발급한 결제 키
 * @param amount          결제사 답의 결제 금액. 승인 뒤 일부가 취소돼도 처음 승인한 금액이다
 * @param method          결제수단
 * @param pgTransactionId 결제사의 마지막 거래 키
 */
public record PgPaymentSnapshot(
	String paymentNumber,
	String pgPaymentKey,
	Integer amount,
	PgMethod method,
	String pgTransactionId
) {

	/** 승인으로 나뉜 답의 결제를 드러난 승인으로 옮긴다 */
	public PgApproval toApproval() {
		return PgApproval.of(paymentNumber, pgPaymentKey, amount, method, pgTransactionId);
	}
}
