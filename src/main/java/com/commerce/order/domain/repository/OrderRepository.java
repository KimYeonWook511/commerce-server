package com.commerce.order.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;

public interface OrderRepository {

	Order save(Order order);

	Optional<Order> findById(Long orderId);

	Optional<Order> findByIdForUpdate(Long orderId);

	Optional<Order> findByIdAndMemberIdForUpdate(Long orderId, Long memberId);

	Optional<Order> findByIdAndMemberIdWithItems(Long orderId, Long memberId);

	Optional<Order> findByIdWithItems(Long orderId);

	/**
	 * 회원의 주문을 최신순으로 품목과 함께 읽는다. {@code beforeOrderId}보다 앞선 주문부터 {@code limit}건이고,
	 * null이면 가장 최근 주문부터다.
	 */
	List<Order> findPageByMemberIdWithItems(Long memberId, Long beforeOrderId, int limit);

	List<Order> findExpiredOrdersAfterId(OrderStatus status, LocalDateTime cutoff, Long lastId, int limit);

	Optional<Order> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);
}
