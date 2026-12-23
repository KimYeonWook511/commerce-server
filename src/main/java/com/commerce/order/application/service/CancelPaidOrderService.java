package com.commerce.order.application.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderCancelPlan;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.StockChangeReason;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제된 주문 취소를 한 트랜잭션으로 묶는다. 주문 취소·환불 의도·재고 복구가 함께 커밋된다.
 *
 * <p>주문과 결제를 함께 커밋하는 것은 aggregate당 한 트랜잭션이라는 통상 원칙과 어긋나지만, 나누면
 * 주문은 취소됐는데 되돌릴 근거가 아직 없는 순간이 생긴다. 대사는 환불 행이 있으면 집행하고 정당성을
 * 다시 묻지 않으므로, 그 전제가 이 트랜잭션 경계 위에 서 있다.
 *
 * <p>다른 트랜잭션 서비스를 부르지 않고 리포지토리와 도메인 객체를 직접 다룬다 — 환불을 "찾거나
 * 만드는" 별도의 문을 두면 트랜잭션 없이 불러 정당한 조건 없는 환불만 커밋될 수 있다.
 *
 * <p>결제사 호출은 이 트랜잭션에 들어오지 않는다. 행 락을 쥔 채 외부 응답을 기다리게 되기 때문이며,
 * 커밋 뒤에 흐름을 조립하는 자리가 부른다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CancelPaidOrderService {

	private final OrderRepository orderRepository;
	private final PaymentRepository paymentRepository;
	private final RefundRepository refundRepository;
	private final IncreaseStockService increaseStockService;

	/**
	 * 결제된 주문을 취소하고 되돌릴 환불을 연다. 거부 조건이 겹치면 주문 확인, 취소 멱등 키, 주문 상태, 취소
	 * 줄 순서로 먼저 걸리는 것이 답한다.
	 *
	 * <p>같은 취소 멱등 키의 회원 환불이 이미 있으면 주문·재고·결제 어느 것도 건드리지 않고 앞선 결과를
	 * 돌려주거나 거절한다. 그 판정을 주문 행을 잠근 뒤에 해야 같은 주문의 두 요청이 함께 지나가지 않는다.
	 */
	@Transactional
	public CancelPaidOrderResult cancelPaidOrder(
		Long memberId, Long orderId, String idempotencyKey, List<OrderCancelLine> requestedLines) {
		// 남의 주문 번호를 실으면 그 주문이 있는지조차 드러나지 않는다.
		Order order = orderRepository.findByIdAndMemberIdForUpdate(orderId, memberId)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND));

		Optional<Refund> existing = refundRepository.findMemberRefund(memberId, idempotencyKey);
		if (existing.isPresent()) {
			return replay(order, existing.get(), requestedLines);
		}

		order.checkCancellable();
		// 승인 결과를 모르는 결제가 걸려 있으면 얼마를 돌려줘야 하는지가 아직 정해지지 않았다.
		// 성공한 결제가 주문 자리를 놓지 않아 지금은 이 조합이 서지 않지만, 그 성질이 상태 플래그와
		// 자리의 유일 제약에 흩어져 있어 한쪽이 바뀌면 되살아난다. 돈이 걸린 자리라 안전망으로 남긴다.
		if (paymentRepository.existsUnknownByOrderId(orderId)) {
			throw new OrderException(OrderErrorCode.ORDER_REFUND_NOT_AVAILABLE);
		}

		Payment payment = paymentRepository.findSucceededByMemberIdAndOrderId(memberId, orderId)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_REFUND_TARGET_NOT_FOUND));
		if (payment.getApprovedAmount() == null) {
			throw new OrderException(OrderErrorCode.ORDER_REFUND_NOT_AVAILABLE);
		}

		// 무엇을 얼마나 취소할지는 주문이 정한다. 잔여수량이 저장되지 않는 파생값이라, 계산이 이 흐름으로
		// 나오면 도메인이 자기 불변식을 잃는다.
		OrderCancelPlan plan = order.planCancellation(requestedLines);
		// 승인 금액이 아니라 주문이 계산한 값어치로 환불을 연다.
		Refund refund = payment.openRefund(
			Optional.empty(), memberId, plan.cancelAmount(), RefundReason.ORDER_CANCELED, idempotencyKey);
		// 돌려주기로 한 금액이 올라 결제 버전이 바뀐다. 같은 결제 행을 그사이 다른 흐름이 고쳤으면 여기서
		// 충돌하고, 부른 쪽이 처음부터 다시 판정한다. 환불 저장의 flush가 결제를 함께 밀어내기 전에 저장해야
		// 충돌이 결제 행의 것으로 드러난다.
		paymentRepository.saveChecked(payment);
		// 취소 품목 내역이 환불 식별자를 적으므로 환불을 먼저 저장해 그 값을 얻는다.
		Refund savedRefund = refundRepository.save(refund);

		order.applyCancellation(plan, savedRefund.getId());

		// 재고 복구가 이 묶음의 맨 뒤다. 앞에 두면 재고 행 락을 쥔 채 뒤 작업을 기다린다.
		restoreStock(order, plan);

		orderRepository.save(order);

		log.info("결제된 주문 취소 접수 orderId={} memberId={} paymentId={} refundId={} refundAmount={} lineCount={}",
			orderId, memberId, payment.getId(), savedRefund.getId(), savedRefund.getAmount(), plan.lines().size());

		return CancelPaidOrderResult.accepted(order, savedRefund, payment.remainingRefundableAmount());
	}

	/**
	 * 같은 취소 멱등 키로 다시 온 요청에 앞선 결과를 돌려준다. 그 환불이 다른 주문의 것이거나 다른 품목·수량의
	 * 것이면 거절한다. 주문 상태를 보지 않으므로 모두 취소된 주문이어도 같은 요청이면 결과를 받는다.
	 *
	 * <p>환불 금액은 받아들일 때의 값이고, 더 취소할 수 있는 금액은 그 결제의 지금 값이다.
	 */
	private CancelPaidOrderResult replay(Order order, Refund previous, List<OrderCancelLine> requestedLines) {
		Payment refunded = paymentRepository.findById(previous.getPaymentId())
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_REFUND_TARGET_NOT_FOUND));
		if (!order.getId().equals(refunded.getOrderId())
			|| !order.matchesCancellation(previous.getId(), requestedLines)) {
			throw new OrderException(OrderErrorCode.CANCEL_IDEMPOTENCY_KEY_CONFLICT);
		}
		log.info("같은 취소 멱등 키의 환불이 이미 있어 앞선 취소 결과를 돌려준다 orderId={} refundId={}",
			order.getId(), previous.getId());
		return CancelPaidOrderResult.replayed(order, previous, refunded.remainingRefundableAmount());
	}

	/**
	 * 이번에 취소한 품목만 골라 그 요청 수량만큼 재고를 돌려놓는다. 상품 식별자 오름차순으로 도는 것은
	 * 재고 행 교착을 피하는 계약이라 취소 대상이 줄어도 그대로 지킨다.
	 */
	private void restoreStock(Order order, OrderCancelPlan plan) {
		Map<Long, Integer> quantityByOrderItemId = plan.lines().stream()
			.collect(Collectors.toMap(OrderCancelLine::orderItemId, OrderCancelLine::quantity));

		order.getOrderItems().stream()
			.filter(item -> quantityByOrderItemId.containsKey(item.getId()))
			.sorted(Comparator.comparing(OrderItem::getProductId))
			.forEach(item -> increaseStockService.increase(
				item.getProductId(), quantityByOrderItemId.get(item.getId()),
				StockChangeReason.ORDER_CANCELED, order.getId()));
	}

	/**
	 * 커밋된 사실을 흐름 조립 자리에 넘기는 결과.
	 *
	 * @param remainingAmount 앞으로 더 취소할 수 있는 금액. 승인 금액에서 돌려주기로 한 금액을 뺀 값이며,
	 *                        한도를 재는 것과 같은 계산이라 응답이 그것을 그대로 쓴다
	 * @param replayed        같은 요청 키의 환불이 이미 있어 앞선 결과를 그대로 돌려준 것인지
	 */
	public record CancelPaidOrderResult(Order order, Refund refund, long remainingAmount, boolean replayed) {

		public static CancelPaidOrderResult accepted(Order order, Refund refund, long remainingAmount) {
			return new CancelPaidOrderResult(order, refund, remainingAmount, false);
		}

		public static CancelPaidOrderResult replayed(Order order, Refund refund, long remainingAmount) {
			return new CancelPaidOrderResult(order, refund, remainingAmount, true);
		}
	}
}
