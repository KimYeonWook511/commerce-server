package com.commerce.order.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.DuplicateOrderAttemptException;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class OrderRepositoryAdapter implements OrderRepository {

	/** 같은 회원의 다른 주문 생성이 먼저 잡았다는 뜻의 유일 제약들. MySQL은 앞에 테이블 이름을 붙여 알린다 */
	private static final List<String> UK_ORDER_ATTEMPT = List.of(
		"uk_order_in_progress_member", "uk_order_member_idempotency");

	private final JpaOrderRepository jpaOrderRepository;

	/**
	 * 진행 중 자리와 주문 멱등 키의 유일 제약 위반만 도메인 예외로 옮긴다. 나머지 무결성 위반은 회원이 할 수
	 * 있는 일이 없는 결함이라 그대로 올려 안전망이 받게 한다. 제약 이름을 볼 수 있는 것이 이 자리뿐이다.
	 */
	@Override
	public Order save(Order order) {
		try {
			return jpaOrderRepository.saveAndFlush(order);
		} catch (DataIntegrityViolationException ex) {
			if (violatesOrderAttemptUnique(ex)) {
				throw new DuplicateOrderAttemptException();
			}
			throw ex;
		}
	}

	private static boolean violatesOrderAttemptUnique(DataIntegrityViolationException ex) {
		if (!(ex.getCause() instanceof ConstraintViolationException cause) || cause.getConstraintName() == null) {
			return false;
		}
		String constraintName = cause.getConstraintName().toLowerCase();
		return UK_ORDER_ATTEMPT.stream().anyMatch(constraintName::contains);
	}

	/**
	 * flush를 이 프레임으로 당겨 행 버전 충돌을 여기서 확정하고 도메인 예외로 바꾼다. 충돌 뒤 트랜잭션은
	 * rollback-only라 catch 안에서 더 쓰지 않는다.
	 */
	@Override
	public Order saveChecked(Order order) {
		try {
			return jpaOrderRepository.saveAndFlush(order);
		} catch (ObjectOptimisticLockingFailureException ex) {
			throw new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED, ex);
		}
	}

	@Override
	public Optional<Order> findByInProgressMemberId(Long memberId) {
		return jpaOrderRepository.findByInProgressMemberId(memberId);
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
