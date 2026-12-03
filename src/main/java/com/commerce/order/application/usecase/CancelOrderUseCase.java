package com.commerce.order.application.usecase;

import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.port.OrderIdempotencyStore;
import com.commerce.order.application.service.CancelPaidOrderService;
import com.commerce.order.application.service.CancelPaidOrderService.CancelPaidOrderResult;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.OrderIdempotencyStoreUnavailableException;
import com.commerce.payment.domain.exception.DuplicateRefundRequestException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 자기 주문을 취소하는 흐름을 조립한다. 멱등키를 선점한 뒤 취소 트랜잭션을 커밋한다. 환불은
 * 접수까지만 하고 결제사로 보내지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CancelOrderUseCase {

	private final OrderIdempotencyStore orderIdempotencyStore;
	private final CancelPaidOrderService cancelPaidOrderService;

	@Value("${order.idempotency.ttl-seconds:60}")
	private long idempotencyTtlSeconds;

	/**
	 * 주문을 취소한다. 결제완료 주문만 받는다 — 결제 전 주문은 결제완료 취소 관문의 취소 가능 판정에
	 * 걸려 거부되고, 취소로 종착한 주문은 같은 요청 키의 환불이 있으면 그 결과를 그대로 돌려준다.
	 *
	 * <p>취소할 품목 줄이 비어 있으면 잔여가 남은 품목 전부를 취소한다. 그 판정은 주문이 하고 여기서는
	 * 받은 그대로 넘긴다.
	 *
	 * <p>선점을 못 잡은 쪽에게 "같은 요청이 처리 중"을 돌려준다. 그 창은 주문 취소·환불 의도·재고 복구를
	 * 한 번에 커밋하는 동안이라 넓고, 진 쪽이 서버 오류를 받으면 돈은 돌아가는 중인데 회원은 취소가 안 된
	 * 줄 알고 다시 요청한다.
	 */
	public OrderCancelResult cancel(
		Long memberId, Long orderId, String idempotencyKey, List<OrderCancelLine> requestedLines) {
		if (!StringUtils.hasText(idempotencyKey)) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		boolean reserved;
		try {
			reserved = orderIdempotencyStore.reserveCancel(
				orderId, idempotencyKey, Duration.ofSeconds(idempotencyTtlSeconds));
		} catch (OrderIdempotencyStoreUnavailableException ex) {
			// 선점 저장소가 죽으면 DB 유일 제약 경로로 물러난다. 표시를 만들지 못했으므로 해제하지 않는다.
			log.warn("주문 취소 선점 저장소 장애, DB 유일 제약으로 물러난다: orderId={}, key={}", orderId, idempotencyKey);
			return cancelPaidOrder(memberId, orderId, idempotencyKey, requestedLines);
		}

		if (!reserved) {
			throw new OrderException(OrderErrorCode.ORDER_CANCEL_IN_PROGRESS);
		}

		try {
			return cancelPaidOrder(memberId, orderId, idempotencyKey, requestedLines);
		} finally {
			// 트랜잭션을 열지 않는 계층이라 이 finally 는 취소 트랜잭션이 끝난 뒤에 돈다.
			orderIdempotencyStore.clearCancel(orderId, idempotencyKey);
		}
	}

	private OrderCancelResult cancelPaidOrder(
		Long memberId, Long orderId, String idempotencyKey, List<OrderCancelLine> requestedLines) {
		CancelPaidOrderResult canceled = commitCancel(memberId, orderId, idempotencyKey, requestedLines);
		OrderCancelRefundStatus refundStatus = OrderCancelRefundStatus.from(canceled.refund().getStatus());
		if (!canceled.replayed()) {
			log.info("주문 취소 완료 orderId={} memberId={} refundStatus={}", orderId, memberId, refundStatus);
		}
		return answer(canceled, refundStatus);
	}

	private OrderCancelResult answer(CancelPaidOrderResult canceled, OrderCancelRefundStatus refundStatus) {
		return OrderCancelResult.withRefund(
			canceled.order(), refundStatus, canceled.refund().getAmount(), canceled.remainingAmount());
	}

	/**
	 * 유일 제약이 선점 층의 안전망이다. 부딪혔다는 것은 같은 요청을 다른 쪽이 먼저 잡았다는 뜻이라 회원이
	 * 할 일이 같고, 그래서 응답도 선점에 진 쪽과 같다. 서버 오류로 내보내지 않는다.
	 *
	 * <p>같은 요청 키의 환불이 이미 있다는 것만 여기로 온다. 이 트랜잭션은 주문·환불·재고·결제를 함께
	 * 저장해 필수값 누락·외래 키 위반도 일어날 수 있는데, 그것은 회원이 할 수 있는 일이 없는 결함이라
	 * 여기서 잡지 않고 안전망으로 보낸다. 무엇에 부딪혔는지 가르는 것은 제약 이름을 볼 수 있는
	 * persistence adapter의 몫이다.
	 */
	private CancelPaidOrderResult commitCancel(
		Long memberId, Long orderId, String idempotencyKey, List<OrderCancelLine> requestedLines) {
		try {
			return cancelPaidOrderService.cancelPaidOrder(memberId, orderId, idempotencyKey, requestedLines);
		} catch (DuplicateRefundRequestException ex) {
			log.info("주문 취소가 유일 제약에 막힘 orderId={} memberId={}", orderId, memberId);
			throw new OrderException(OrderErrorCode.ORDER_CANCEL_IN_PROGRESS);
		}
	}
}
