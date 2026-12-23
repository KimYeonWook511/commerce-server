package com.commerce.order.application.service;

import java.util.Comparator;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.StockChangeReason;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 자기 결제 전 주문을 포기한다. 결제 대기인 시도를 닫고 주문을 취소하며 재고를 같은 트랜잭션에서 돌려,
 * 취소로 보이는 때 재고가 이미 돌아와 있다.
 *
 * <p>주문 행을 먼저 잠그고 결제를 읽는다. 승인 직전 쓰기·주문 만료도 주문 → 결제 순으로 잡아 같은 주문에서 하나씩
 * 처리된다. 포기가 먼저 커밋되면 승인 직전 쓰기는 취소를 보고 결제사를 부르지 않는다.
 *
 * <p>결제 시도나 주문 행 저장이 경합에 지면 잡지 않고 내보내, 트랜잭션 밖의 부르는 쪽이 처음부터 다시 판정한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AbandonOrderService {

	private final OrderRepository orderRepository;
	private final PaymentRepository paymentRepository;
	private final IncreaseStockService increaseStockService;

	@Transactional
	public OrderAbandonResult abandon(Long memberId, Long orderId) {
		// 첫 읽기가 이 잠금이어야 한다. 일반 읽기가 먼저 나가면 그때 스냅샷이 정해져, 승인 직전 쓰기가 먼저 커밋한
		// 확인 중을 보지 못한다. 남의 주문은 없는 주문과 같은 답이다.
		Order order = orderRepository.findByIdAndMemberIdForUpdate(orderId, memberId)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND));

		Optional<Payment> activePayment = paymentRepository.findActiveByOrderId(orderId);
		boolean hasPendingPayment = activePayment.filter(payment -> payment.getStatus().isPending()).isPresent();
		if (order.decideAbandon(hasPendingPayment) == Order.AbandonDecision.ALREADY_CANCELED) {
			log.info("이미 취소된 주문이라 포기로 바꾸지 않는다 orderId={} memberId={}", orderId, memberId);
			return OrderAbandonResult.from(order);
		}

		activePayment.ifPresent(this::closeWithOrder);
		order.cancelBeforePayment();
		// 충돌 확정뿐 아니라, 자리 비우기를 재고 잠금보다 먼저 DB에 내보내는 순서에도 기댄다.
		orderRepository.saveChecked(order);

		restoreStock(order);

		log.info("기존 주문 포기 orderId={} memberId={} itemCount={}", orderId, memberId, order.getOrderItems().size());
		return OrderAbandonResult.from(order);
	}

	/**
	 * 남은 활성 시도는 결제 대기뿐이다. 확인 중이면 판정이 거부했고, 성공한 시도는 주문을 결제 완료로 바꾼 트랜잭션에서
	 * 생긴다.
	 */
	private void closeWithOrder(Payment payment) {
		if (!payment.tryExpire(PaymentCloseCode.ORDER_ABANDONED)) {
			throw new IllegalStateException("결제 전 주문에 승인을 부른 뒤의 결제가 걸려 있다 paymentId=" + payment.getId());
		}
		paymentRepository.saveChecked(payment);
		log.info("기존 주문 포기로 결제 종결 paymentId={} orderId={}", payment.getId(), payment.getOrderId());
	}

	/** 재고 행 교착을 피하려고 상품 번호 순으로 잠근다 */
	private void restoreStock(Order order) {
		order.getOrderItems().stream()
			.sorted(Comparator.comparing(OrderItem::getProductId))
			.forEach(item -> increaseStockService.increase(
				item.getProductId(), item.getQuantity(), StockChangeReason.ORDER_ABANDONED, order.getId()));
	}
}
