package com.commerce.payment.infrastructure.persistence;

import com.commerce.payment.domain.PaymentStatus;

/**
 * 한 주문에서 같은 상태인 결제 시도들의 환불.
 *
 * @param paymentStatus   그 환불이 달린 결제 시도의 상태
 * @param refundCount     환불 수. 완료된 것도 센다
 * @param incompleteCount 완료되지 않은 환불 수
 */
public record OrderRefundRow(Long orderId, PaymentStatus paymentStatus, Long refundCount, Long incompleteCount) {
}
