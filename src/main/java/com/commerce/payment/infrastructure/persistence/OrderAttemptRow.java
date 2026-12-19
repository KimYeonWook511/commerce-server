package com.commerce.payment.infrastructure.persistence;

import com.commerce.payment.domain.PaymentStatus;

/**
 * 한 주문에서 같은 상태인 결제 시도들.
 *
 * @param refundOpenedAmount 그 시도들이 돌려주기로 한 금액의 합
 */
public record OrderAttemptRow(Long orderId, PaymentStatus status, Long refundOpenedAmount) {
}
