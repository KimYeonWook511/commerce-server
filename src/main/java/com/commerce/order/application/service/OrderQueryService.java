package com.commerce.order.application.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.application.dto.InProgressOrderDetailResult;
import com.commerce.order.application.dto.InProgressOrderResult;
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderHistoryResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.RefundSummaryResult;
import com.commerce.order.application.port.OrderHistoryPaymentReader;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.application.port.ProductNameReader;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts.RefundFacts;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderHistoryStatus;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderRefundSummary;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 자기 주문을 읽는다. 주문 수와 상관없이 쿼리 수가 같도록 상품 이름과 결제 사실은 주문을 다 읽은 뒤
 * 한 번에 모아 읽는다.
 *
 * <p>주문 내역의 목록과 상세는 주문·결제 시도·환불을 REPEATABLE READ 트랜잭션 하나에서 읽는다. 첫 읽기 때의 모습을
 * 끝까지 보여 주므로 응답 하나의 구분, 취소된 수량, 환불 요약이 같은 때의 값이다. 격리 수준을 낮추면 이 보장이
 * 깨진다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderQueryService {

	private final OrderRepository orderRepository;
	private final ProductNameReader productNameReader;
	private final OrderHistoryPaymentReader orderHistoryPaymentReader;
	private final PendingPaymentReader pendingPaymentReader;
	private final OrderPaymentDeadline orderPaymentDeadline;
	private final Clock clock;

	/**
	 * 보일 만한 결제 시도가 있는 주문만 결제 쪽에서 골라 나눠 읽는다. 보이지 않는 주문이 끼어 있어도 개수가 줄지
	 * 않고, 한 번 조회의 쿼리 수가 정해진다.
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public OrderListResult getMyOrders(Long memberId, Long cursor, int size) {
		// 한 건 더 읽어 다음 페이지가 있는지 안다
		List<Long> fetchedIds = orderHistoryPaymentReader.findVisibleOrderIds(memberId, cursor, size + 1);
		boolean hasNext = fetchedIds.size() > size;
		List<Long> orderIds = hasNext ? fetchedIds.subList(0, size) : fetchedIds;

		List<Order> orders = orderRepository.findAllByIdInAndMemberIdWithItems(orderIds, memberId);
		Map<Long, String> productNames = productNameReader.findNamesByIds(productIds(orders));
		Map<Long, OrderHistoryPaymentFacts> facts = orderHistoryPaymentReader.findFactsByOrderIds(orderIds);

		List<OrderHistoryResult> entries = orders.stream()
			.flatMap(order -> historyStatus(order, facts.get(order.getId()))
				.map(status -> entry(order, status, facts.get(order.getId()), productNames))
				.stream())
			.toList();
		return new OrderListResult(entries, hasNext ? orderIds.getLast() : null);
	}

	/** 남의 주문과 주문 내역에 보이지 않는 주문은 없는 주문과 같은 응답을 받아 있는지조차 드러나지 않는다 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public OrderHistoryDetailResult getMyOrder(Long memberId, Long orderId) {
		Order order = orderRepository.findByIdAndMemberIdWithItems(orderId, memberId)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND));
		Map<Long, String> productNames = productNameReader.findNamesByIds(productIds(List.of(order)));
		OrderHistoryPaymentFacts facts = orderHistoryPaymentReader.findFactsByOrderIds(List.of(orderId)).get(orderId);
		if (facts == null) {
			throw new OrderException(OrderErrorCode.ORDER_NOT_FOUND);
		}
		OrderHistoryStatus status = historyStatus(order, facts)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND));

		OrderHistoryResult entry = entry(order, status, facts, productNames);
		List<OrderItemResult> items = sortedItems(order).stream()
			.map(item -> OrderItemResult.of(item, productNames.get(item.getProductId())))
			.toList();
		return new OrderHistoryDetailResult(
			entry.orderId(),
			entry.orderedAt(),
			entry.totalPrice(),
			entry.productName(),
			entry.itemCount(),
			entry.historyStatus(),
			entry.cancelRefund(),
			entry.rejectedRefund(),
			items
		);
	}

	/**
	 * 회원의 진행 중 자리를 쥔 주문이 아직 진행 중일 때만 돌려준다. 만료 시점이 지났는데 아직 취소되지 않은 주문은
	 * 자리를 쥐고 있어도 진행 중이 아니라 없다고 답한다. 지금 시각은 결제 시작과 같은 시계에서 읽어 두 쪽이 같은
	 * 주문을 다르게 판단하지 않는다.
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public InProgressOrderResult getInProgressOrder(Long memberId) {
		Order order = orderRepository.findByInProgressMemberId(memberId).orElse(null);
		if (order == null) {
			return InProgressOrderResult.none();
		}
		String pendingPaymentNumber = pendingPaymentReader.findPendingPaymentNumbers(List.of(order.getId()))
			.get(order.getId());
		if (!order.isInProgress(LocalDateTime.now(clock), orderPaymentDeadline, pendingPaymentNumber != null)) {
			return InProgressOrderResult.none();
		}

		Map<Long, String> productNames = productNameReader.findNamesByIds(productIds(List.of(order)));
		List<InProgressOrderDetailResult.Item> items = sortedItems(order).stream()
			.map(item -> InProgressOrderDetailResult.Item.of(item, productNames.get(item.getProductId())))
			.toList();
		return new InProgressOrderResult(new InProgressOrderDetailResult(
			order.getId(), order.getTotalPrice(), order.getOrderSource(), pendingPaymentNumber, items));
	}

	/**
	 * 보일 만한 결제 시도가 있는데 구분이 없는 것은 결제 쪽 불변식이 깨졌을 때뿐이다. 목록은 그 주문을 빼고 상세는
	 * 없는 주문으로 답하되, 사람이 찾아볼 수 있게 남긴다.
	 */
	private static Optional<OrderHistoryStatus> historyStatus(Order order, OrderHistoryPaymentFacts facts) {
		if (facts == null) {
			return Optional.empty();
		}
		Optional<OrderHistoryStatus> status = OrderHistoryStatus.of(
			order.getStatus(), facts.hasPendingAttempt(), facts.hasSucceededAttempt(), facts.hasRejectedAttempt());
		if (status.isEmpty()) {
			log.error("주문 내역 구분 없음 orderId={} memberId={} orderStatus={}",
				order.getId(), order.getMemberId(), order.getStatus());
		}
		return status;
	}

	private static OrderHistoryResult entry(
		Order order,
		OrderHistoryStatus status,
		OrderHistoryPaymentFacts facts,
		Map<Long, String> productNames
	) {
		List<OrderItem> items = sortedItems(order);
		return new OrderHistoryResult(
			order.getId(),
			order.getCreatedAt().atZone(ZoneId.systemDefault()).toOffsetDateTime(),
			order.getTotalPrice(),
			productNames.get(items.getFirst().getProductId()),
			items.size(),
			status,
			refundSummary(facts.cancelRefund()),
			refundSummary(facts.rejectedRefund())
		);
	}

	private static RefundSummaryResult refundSummary(RefundFacts refund) {
		return OrderRefundSummary.of(refund.amount(), refund.refundCount(), refund.hasIncompleteRefund())
			.map(RefundSummaryResult::from)
			.orElse(null);
	}

	private static List<Long> productIds(List<Order> orders) {
		return orders.stream()
			.flatMap(order -> order.getOrderItems().stream())
			.map(OrderItem::getProductId)
			.distinct()
			.toList();
	}

	/** fetch join은 자식 순서를 보장하지 않아 담은 순서대로 다시 세운다 */
	private static List<OrderItem> sortedItems(Order order) {
		return order.getOrderItems().stream()
			.sorted(Comparator.comparing(OrderItem::getId))
			.toList();
	}
}
