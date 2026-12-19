package com.commerce.order.domain.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;

public interface OrderRepository {

	/** 진행 중 자리나 주문 멱등 키의 유일 제약에 부딪히면 {@code DuplicateOrderAttemptException}이다 */
	Order save(Order order);

	/** 행 버전 충돌을 이 호출 안에서 {@code ORDER_CONCURRENTLY_MODIFIED}로 확정한다. 저장은 뒤 쓰기보다 먼저 DB에 나간다 */
	Order saveChecked(Order order);

	Optional<Order> findById(Long orderId);

	/** 그 회원의 진행 중 자리를 쥔 주문 */
	Optional<Order> findByInProgressMemberId(Long memberId);

	Optional<Order> findByIdForUpdate(Long orderId);

	Optional<Order> findByIdAndMemberIdForUpdate(Long orderId, Long memberId);

	Optional<Order> findByIdAndMemberIdWithItems(Long orderId, Long memberId);

	Optional<Order> findByIdWithItems(Long orderId);

	/** 주어진 주문 가운데 그 회원의 것만 품목과 함께 읽는다. 주문 번호가 큰 것부터다 */
	List<Order> findAllByIdInAndMemberIdWithItems(Collection<Long> orderIds, Long memberId);

	List<Order> findExpiredOrdersAfterId(OrderStatus status, LocalDateTime cutoff, Long lastId, int limit);

	Optional<Order> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);
}
