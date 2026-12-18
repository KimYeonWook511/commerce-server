package com.commerce.payment.application.service;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.dto.OtherApprovalResult;
import com.commerce.payment.application.port.CartItemSubtractor;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.policy.ApprovalAcceptance;
import com.commerce.payment.domain.policy.ApprovalDecision;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제 도메인 밖까지 바꾸는 유일한 트랜잭션 자리. 드러난 승인을 시도에 확정하는 것과 그 주문을 결제 완료로
 * 바꾸는 것, 받아들이지 않을 때 환불을 접수하는 것이 한 번에 커밋된다 — 나누면 돈은 나갔는데 주문이 안 잡힌
 * 상태나 환불이 빠진 받아들이지 않음이 남는다.
 *
 * <p>장바구니 주문의 결제 완료는 구매자의 장바구니에서 주문 수량을 빼는 것까지 함께 커밋한다. 그래서 결제 완료가
 * 보이면 이미 빠져 있고, 빼기가 실패하면 완료 확정도 롤백돼 시도가 확인 중으로 남아 대사가 다시 확정한다.
 *
 * <p>다른 트랜잭션 서비스를 부르지 않고 리포지토리와 도메인 메서드를 직접 다룬다. 불려 간 서비스가 따로
 * 커밋하는 순간 두 시도에 걸친 확정이 한 트랜잭션이 아니게 된다.
 *
 * <p>주문 식별자를 인자로 받아 <b>결제를 읽기 전에</b> 주문 행을 잠근다. 결제를 먼저 읽으면 잠금 뒤에도 그
 * 값이 갱신되지 않아, 같은 결제의 확정이 겹쳤을 때 뒤에 온 쪽이 앞선 확정을 못 보고 한 번 더 확정한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentApprovalService {

	private final PaymentRepository paymentRepository;
	private final OrderRepository orderRepository;
	private final RefundRepository refundRepository;
	private final CartItemSubtractor cartItemSubtractor;

	/**
	 * 이 결제 번호의 승인을 그 시도에 확정한다. 승인 요청 흐름과 다시 확인이 이 한 자리를 함께 쓴다. 끝난
	 * 시도인지는 받아들일 수 있는 승인 판정이 정한다.
	 *
	 * @throws IllegalStateException 시도가 잠근 주문의 것이 아닐 때. 부르는 쪽의 결함이라 다시 판정하지 않는다
	 */
	@Transactional
	public ApprovalDecision complete(Long paymentId, Long orderId, PgApproval approval) {
		Order order = lockOrder(orderId);
		Payment payment = loadOf(paymentId, orderId);
		return confirm(order, payment, approval);
	}

	/**
	 * 이 시도로 보낸 결제 키의 승인이 다른 결제 번호의 것으로 드러났다. 그 번호의 시도에 승인을 확정하는 것과
	 * 이 시도를 실패로 끝내는 것을 함께 커밋한다 — 이 시도의 실패만 커밋된 채 멈추면 드러난 승인의 환불이
	 * 접수되지 않고, 함께 롤백되면 이 시도가 확인 중으로 남아 다음 다시 확인이 같은 답으로 다시 넘긴다.
	 *
	 * <p>그 번호의 시도는 요청한 회원으로 거르지 않는다. 결제사 승인이 실제로 있는 결제 번호를 반영하는 일이라
	 * 남의 시도에 대한 요청이 아니다.
	 *
	 * @param otherPaymentId 그 번호의 시도. 없으면 null이고 이 시도만 끝낸다
	 * @param otherOrderId   그 번호의 시도의 주문. 시도가 없으면 null이다
	 * @throws IllegalStateException 그 번호의 시도가 잠근 주문의 것이 아닐 때
	 */
	@Transactional
	public OtherApprovalResult completeOtherAndFail(
		Long otherPaymentId,
		Long otherOrderId,
		Long paymentId,
		PgApproval approval
	) {
		ApprovalDecision otherDecision = ApprovalDecision.noChange();
		if (otherPaymentId != null) {
			Order otherOrder = lockOrder(otherOrderId);
			Payment other = loadOf(otherPaymentId, otherOrderId);
			otherDecision = confirm(otherOrder, other, approval);
		}

		Payment payment = load(paymentId);
		boolean thisFailed = payment.failByRevealedOther(approval);
		if (thisFailed) {
			paymentRepository.saveChecked(payment);
			log.info("다른 결제 번호의 승인이 드러나 결제 실패 종결 paymentId={} orderId={} revealedPaymentNumber={}",
				paymentId, payment.getOrderId(), approval.paymentNumber());
		}
		return new OtherApprovalResult(otherDecision, thisFailed);
	}

	private ApprovalDecision confirm(Order order, Payment payment, PgApproval approval) {
		ApprovalDecision decision = ApprovalAcceptance.decide(
			payment.getStatus(), order.getStatus() == OrderStatus.INIT, order.getTotalPrice(), approval);
		switch (decision.type()) {
			case NO_CHANGE -> log.info("드러난 승인이 끝난 시도의 것이라 바꾸지 않는다 paymentId={} status={}",
				payment.getId(), payment.getStatus());
			case COMPLETE -> {
				payment.succeed(approval);
				order.completePayment();
				paymentRepository.saveChecked(payment);
				orderRepository.save(order);
				boolean removesFromCart = order.removesFromCartOnPayment();
				if (removesFromCart) {
					cartItemSubtractor.subtract(order.getMemberId(), orderedQuantitiesOf(order));
				}
				log.info("결제 승인 완료 paymentId={} orderId={} approvedAmount={} removedFromCart={}",
					payment.getId(), order.getId(), approval.approvedAmount(), removesFromCart);
			}
			case REJECT -> {
				Optional<Refund> refund = payment.reject(decision.closeCode(), approval);
				paymentRepository.saveChecked(payment);
				refund.ifPresent(refundRepository::save);
				log.info("결제 승인 받아들이지 않음 paymentId={} orderId={} closeCode={} refundAmount={}",
					payment.getId(), order.getId(), decision.closeCode(), approval.approvedAmount());
			}
		}
		return decision;
	}

	private static Map<Long, Integer> orderedQuantitiesOf(Order order) {
		return order.getOrderItems().stream()
			.collect(Collectors.toMap(OrderItem::getProductId, OrderItem::getQuantity));
	}

	private Order lockOrder(Long orderId) {
		return orderRepository.findByIdForUpdate(orderId)
			.orElseThrow(() -> new IllegalStateException("확정할 시도의 주문이 없다 orderId=" + orderId));
	}

	/** 잠근 주문의 시도인지 본다. 아니면 다른 주문을 잠근 채 확정하게 된다 */
	private Payment loadOf(Long paymentId, Long orderId) {
		Payment payment = load(paymentId);
		if (!payment.belongsTo(orderId)) {
			throw new IllegalStateException(
				"시도가 잠근 주문의 것이 아니다 paymentId=" + paymentId + " orderId=" + orderId);
		}
		return payment;
	}

	private Payment load(Long paymentId) {
		return paymentRepository.findById(paymentId)
			.orElseThrow(() -> new IllegalStateException("확정할 시도가 없다 paymentId=" + paymentId));
	}
}
