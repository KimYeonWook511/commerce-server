package com.commerce.order.application.service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.application.dto.InProgressOrderDetailResult;
import com.commerce.order.application.dto.InProgressOrderResult;
import com.commerce.order.application.dto.OrderDetailResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.OrderPaymentResult;
import com.commerce.order.application.dto.OrderSummaryResult;
import com.commerce.order.application.port.OrderPaymentReader;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.application.port.ProductNameReader;
import com.commerce.order.application.port.dto.OrderPaymentSummary;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

/**
 * 회원이 자기 주문을 읽는다. 주문 수와 상관없이 쿼리 수가 같도록 상품 이름과 결제는 주문을 다 읽은 뒤
 * 한 번에 모아 읽는다.
 */
@Service
@RequiredArgsConstructor
public class OrderQueryService {

	private final OrderRepository orderRepository;
	private final ProductNameReader productNameReader;
	private final OrderPaymentReader orderPaymentReader;
	private final PendingPaymentReader pendingPaymentReader;
	private final OrderPaymentDeadline orderPaymentDeadline;

	@Transactional(readOnly = true)
	public OrderListResult getMyOrders(Long memberId, Long cursor, int size) {
		// 한 건 더 읽어 다음 페이지가 있는지 안다
		List<Order> fetched = orderRepository.findPageByMemberIdWithItems(memberId, cursor, size + 1);
		boolean hasNext = fetched.size() > size;
		List<Order> orders = hasNext ? fetched.subList(0, size) : fetched;

		Map<Long, String> productNames = productNameReader.findNamesByIds(productIds(orders));
		Map<Long, OrderPaymentSummary> payments = orderPaymentReader.findLatestByOrderIds(unpayableByOrderId(orders));

		List<OrderSummaryResult> summaries = orders.stream()
			.map(order -> summary(order, productNames, payments.get(order.getId())))
			.toList();
		return new OrderListResult(summaries, hasNext ? orders.getLast().getId() : null);
	}

	/** 남의 주문은 없는 주문과 같은 응답을 받아 있는지조차 드러나지 않는다 */
	@Transactional(readOnly = true)
	public OrderDetailResult getMyOrder(Long memberId, Long orderId) {
		Order order = orderRepository.findByIdAndMemberIdWithItems(orderId, memberId)
			.orElseThrow(() -> new OrderException(OrderErrorCode.ORDER_NOT_FOUND));

		Map<Long, String> productNames = productNameReader.findNamesByIds(productIds(List.of(order)));
		OrderPaymentSummary payment = orderPaymentReader.findLatestByOrderIds(unpayableByOrderId(List.of(order)))
			.get(orderId);

		List<OrderItemResult> items = sortedItems(order).stream()
			.map(item -> OrderItemResult.of(item, productNames.get(item.getProductId())))
			.toList();
		return new OrderDetailResult(
			order.getId(),
			order.getStatus(),
			order.getTotalPrice(),
			order.getCreatedAt(),
			items,
			payment == null ? null : OrderPaymentResult.from(payment)
		);
	}

	/**
	 * 회원의 진행 중 자리를 쥔 주문이 아직 진행 중일 때만 돌려준다. 만료 시점이 지났는데 아직 취소되지 않은 주문은
	 * 자리를 쥐고 있어도 진행 중이 아니라 없다고 답한다.
	 */
	@Transactional(readOnly = true)
	public InProgressOrderResult getInProgressOrder(Long memberId) {
		Order order = orderRepository.findByInProgressMemberId(memberId).orElse(null);
		if (order == null) {
			return InProgressOrderResult.none();
		}
		String pendingPaymentNumber = pendingPaymentReader.findPendingPaymentNumbers(List.of(order.getId()))
			.get(order.getId());
		if (!order.isInProgress(LocalDateTime.now(), orderPaymentDeadline, pendingPaymentNumber != null)) {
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
	 * 결제할 수 없는지는 마지막 시도가 결제 대기일 때 그 결제 상태에만 쓰인다. 그때는 그 시도가 활성 시도라 확인
	 * 중인 시도가 따로 없으므로 결제 쪽을 읽지 않고 없다고 넘긴다.
	 */
	private Map<Long, Boolean> unpayableByOrderId(List<Order> orders) {
		LocalDateTime now = LocalDateTime.now();
		return orders.stream().collect(Collectors.toMap(
			Order::getId, order -> order.isUnpayable(now, orderPaymentDeadline, false)));
	}

	private static OrderSummaryResult summary(
		Order order,
		Map<Long, String> productNames,
		OrderPaymentSummary payment
	) {
		List<OrderItem> items = sortedItems(order);
		return new OrderSummaryResult(
			order.getId(),
			order.getStatus(),
			order.getTotalPrice(),
			order.getCreatedAt(),
			productNames.get(items.getFirst().getProductId()),
			items.size(),
			payment == null ? null : payment.status()
		);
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
