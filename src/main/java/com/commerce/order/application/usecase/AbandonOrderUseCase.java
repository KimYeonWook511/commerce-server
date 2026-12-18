package com.commerce.order.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.application.service.AbandonOrderService;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

import lombok.RequiredArgsConstructor;

/**
 * 기존 주문 포기가 결제 시도나 주문 행 버전에서 지면 이긴 쪽이 커밋한 상태로 처음부터 다시 판정한다. 다시 읽은
 * 결과로 확인 중이라는 거부나 취소를 받거나, 새로 생긴 결제 대기 시도를 닫고 취소한다.
 */
@Component
@RequiredArgsConstructor
public class AbandonOrderUseCase {

	private final AbandonOrderService abandonOrderService;
	private final ContentionRetry contentionRetry;

	public OrderAbandonResult abandon(Long memberId, Long orderId) {
		return contentionRetry.run("기존 주문 포기",
			() -> abandonOrderService.abandon(memberId, orderId),
			AbandonOrderUseCase::isLoss, AbandonOrderUseCase::exhausted);
	}

	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED
			|| ex instanceof OrderException orderException
			&& orderException.getErrorCode() == OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED;
	}

	private static RuntimeException exhausted(RuntimeException lastLoss) {
		return new OrderException(OrderErrorCode.ABANDON_CONTENTION_EXHAUSTED, lastLoss);
	}
}
