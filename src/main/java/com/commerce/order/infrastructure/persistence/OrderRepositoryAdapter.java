package com.commerce.order.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class OrderRepositoryAdapter implements OrderRepository {

	private final JpaOrderRepository jpaOrderRepository;

	@Override
	public Order save(Order order) {
		return jpaOrderRepository.save(order);
	}

	@Override
	public Optional<Order> findById(Long orderId) {
		return jpaOrderRepository.findById(orderId);
	}

	@Override
	public Optional<Order> findByIdForUpdate(Long orderId) {
		return jpaOrderRepository.findByIdForUpdate(orderId);
	}

	@Override
	public Optional<Order> findByIdAndMemberIdForUpdate(Long orderId, Long memberId) {
		return jpaOrderRepository.findByIdAndMemberIdForUpdate(orderId, memberId);
	}

	@Override
	public Optional<Order> findByIdAndMemberIdWithItems(Long orderId, Long memberId) {
		return jpaOrderRepository.findByIdAndMemberIdWithItems(orderId, memberId);
	}

	@Override
	public Optional<Order> findByIdWithItems(Long orderId) {
		return jpaOrderRepository.findByIdWithItems(orderId);
	}

	/**
	 * 페이지를 먼저 ID로 자르고 품목은 그 ID로 fetch join한다. 컬렉션 fetch join에 limit을 함께 걸면
	 * Hibernate가 전체를 메모리로 읽은 뒤 자른다.
	 */
	@Override
	public List<Order> findPageByMemberIdWithItems(Long memberId, Long beforeOrderId, int limit) {
		List<Long> orderIds = jpaOrderRepository.findIdsByMemberIdBefore(
			memberId,
			beforeOrderId == null ? Long.MAX_VALUE : beforeOrderId,
			PageRequest.of(0, limit)
		);
		if (orderIds.isEmpty()) {
			return List.of();
		}
		return jpaOrderRepository.findAllWithItemsByIdIn(orderIds);
	}

	@Override
	public List<Order> findExpiredOrdersAfterId(
		OrderStatus status,
		LocalDateTime cutoff,
		Long lastId,
		int limit
	) {
		return jpaOrderRepository.findExpiredOrdersAfterId(
			status,
			cutoff,
			lastId,
			PageRequest.of(0, limit, Sort.by("id").ascending())
		);
	}

	@Override
	public Optional<Order> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey) {
		return jpaOrderRepository.findByMemberIdAndIdempotencyKey(memberId, idempotencyKey);
	}
}
