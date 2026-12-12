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
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.usecase.SendRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.exception.DuplicateRefundRequestException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 자기 주문을 취소하는 흐름을 조립한다. 취소와 환불 접수를 커밋한 뒤 그 환불을 바로 결제사로 보내고, 보낸
 * 결과를 응답에 담는다.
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
	private final SendRefundUseCase sendRefundUseCase;
	private final OrderRepository orderRepository;
	private final PaymentRepository paymentRepository;
	private final RefundRepository refundRepository;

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
		if (canceled.replayed()) {
			return OrderCancelResult.withRefund(canceled.order(),
				OrderCancelRefundStatus.from(canceled.refund().getStatus()), canceled.refund().getAmount(),
				canceled.remainingAmount());
		}

		sendRefund(canceled.refund(), orderId);
		OrderCancelResult result = currentResult(canceled);
		log.info("주문 취소 완료 orderId={} memberId={} refundStatus={}", orderId, memberId, result.getRefundStatus());
		return result;
	}

	/**
	 * 접수를 커밋한 뒤 환불을 바로 보낸다. 무슨 일이 나도 받아들인 취소의 결과로 답한다 — 취소와 재고 복구는 이미
	 * 커밋됐고, 보내지 못한 환불은 그 상태로 배치가 맡는다.
	 */
	private void sendRefund(Refund refund, Long orderId) {
		try {
			sendRefundUseCase.sendNow(refund.getId(), refund.basis());
		} catch (RuntimeException ex) {
			log.error("접수한 환불을 보내지 못해 배치에 맡긴다 refundId={} orderId={}", refund.getId(), orderId, ex);
		}
	}

	/** 보낸 결과가 응답에 보이도록 환불·주문·결제를 다시 읽는다 */
	private OrderCancelResult currentResult(CancelPaidOrderResult canceled) {
		Refund refund = refundRepository.findById(canceled.refund().getId())
			.orElseThrow(() -> new IllegalStateException("접수한 환불이 없다 refundId=" + canceled.refund().getId()));
		Order order = orderRepository.findById(canceled.order().getId())
			.orElseThrow(() -> new IllegalStateException("취소한 주문이 없다 orderId=" + canceled.order().getId()));
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new IllegalStateException("환불의 결제가 없다 refundId=" + refund.getId()));
		return OrderCancelResult.withRefund(order, OrderCancelRefundStatus.from(refund.getStatus()),
			refund.getAmount(), payment.remainingRefundableAmount());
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
