package com.commerce.payment.domain;

/**
 * 결제사가 승인한 결제수단. 카드와 간편결제가 아닌 것은 모두 {@link #OTHER}다.
 */
public enum PgMethod {
	CARD,
	EASY_PAY,
	OTHER
}
