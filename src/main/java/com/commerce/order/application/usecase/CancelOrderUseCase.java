package com.commerce.order.application.usecase;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.service.CancelPaidOrderService;
import com.commerce.order.application.service.CancelPaidOrderService.CancelPaidOrderResult;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.payment.domain.exception.DuplicateRefundRequestException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 자기 주문을 취소하는 흐름을 조립한다. 환불은 접수까지만 하고 결제사로 보내지 않는다.
 *
 * <p>동시에 온 취소는 취소 멱등 키의 유일 제약과 결제 행 낙관 락이 막는다. 거기에 진 요청은 이긴 쪽이
 * 커밋한 상태로 처음부터 다시 판정해, 같은 키면 이긴 쪽의 결과를, 남은 수량이 모자라면 계약의 거부를 받는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CancelOrderUseCase {

	private final CancelPaidOrderService cancelPaidOrderService;
	private final ContentionRetry contentionRetry;

	/**
	 * 주문을 취소한다. 취소할 품목 줄이 비어 있으면 남은 품목 전부를 취소한다. 그 판정은 주문이 하고 여기서는
	 * 받은 그대로 넘긴다.
	 */
	public OrderCancelResult cancel(
		Long memberId, Long orderId, String idempotencyKey, List<OrderCancelLine> requestedLines) {
		if (!StringUtils.hasText(idempotencyKey)) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		CancelPaidOrderResult canceled = contentionRetry.run("주문 취소",
			() -> cancelPaidOrderService.cancelPaidOrder(memberId, orderId, idempotencyKey, requestedLines),
			CancelOrderUseCase::isLoss, CancelOrderUseCase::exhausted);
		OrderCancelRefundStatus refundStatus = OrderCancelRefundStatus.from(canceled.refund().getStatus());
		if (!canceled.replayed()) {
			log.info("주문 취소 완료 orderId={} memberId={} refundStatus={}", orderId, memberId, refundStatus);
		}
		return OrderCancelResult.withRefund(
			canceled.order(), refundStatus, canceled.refund().getAmount(), canceled.remainingAmount());
	}

	/**
	 * 유일 제약 위반은 같은 취소 멱등 키의 환불만 여기로 온다. 필수값 누락·외래 키 위반은 회원이 할 수 있는
	 * 일이 없는 결함이라 다시 하지 않고 안전망으로 보낸다. 무엇에 부딪혔는지 가르는 것은 제약 이름을 볼 수
	 * 있는 persistence adapter의 몫이다.
	 */
	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof DuplicateRefundRequestException || isPaymentContention(ex);
	}

	private static boolean isPaymentContention(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED;
	}

	private static RuntimeException exhausted(RuntimeException lastLoss) {
		OrderErrorCode code = isPaymentContention(lastLoss)
			? OrderErrorCode.CANCEL_PAYMENT_CONTENTION_EXHAUSTED
			: OrderErrorCode.CANCEL_IDEMPOTENCY_KEY_CONTENTION_EXHAUSTED;
		return new OrderException(code, lastLoss);
	}
}
