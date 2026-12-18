package com.commerce.payment.domain.repository;

/**
 * 확인 중인 결제 시도가 걸린 주문과 그 시도의 결제 번호.
 *
 * @param orderId       시도의 주문
 * @param paymentNumber 결제사에 보낸 결제 번호
 */
public record PendingPaymentRow(Long orderId, String paymentNumber) {
}
