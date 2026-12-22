package com.commerce.cart.infrastructure.persistence;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartRules;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.repository.CartItemRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class CartItemRepositoryAdapter implements CartItemRepository {

	/** MySQL은 앞에 테이블 이름을 붙여 알린다 */
	private static final String UK_MEMBER_PRODUCT = "uk_cart_item_member_product";
	private static final int MYSQL_DEADLOCK = 1213;

	private final JpaCartItemRepository jpaCartItemRepository;

	@Override
	public CartItem save(CartItem cartItem) {
		return jpaCartItemRepository.save(cartItem);
	}

	@Override
	public Optional<CartItem> findByMemberIdAndProductId(Long memberId, Long productId) {
		return jpaCartItemRepository.findByMemberIdAndProductId(memberId, productId);
	}

	@Override
	public List<CartItem> findAllByMemberIdOrderByCreatedAtDescIdDesc(Long memberId) {
		return jpaCartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(memberId);
	}

	@Override
	public List<CartItem> findAllByMemberIdAndProductIdInForUpdate(Long memberId, Collection<Long> productIds) {
		return jpaCartItemRepository.findAllByMemberIdAndProductIdInForUpdate(memberId, productIds);
	}

	@Override
	public int countByMemberId(Long memberId) {
		return jpaCartItemRepository.countByMemberId(memberId);
	}

	@Override
	public boolean addQuantity(Long memberId, Long productId, int delta) {
		return write(() -> jpaCartItemRepository.addQuantity(
			memberId, productId, delta, CartRules.MAX_QUANTITY, LocalDateTime.now())) > 0;
	}

	@Override
	public boolean insertIfNotFull(CartItem cartItem) {
		return write(() -> jpaCartItemRepository.insertIfNotFull(
			cartItem.getMemberId(), cartItem.getProductId(), cartItem.getQuantity(), CartRules.MAX_ITEMS,
			LocalDateTime.now())) > 0;
	}

	@Override
	public boolean changeQuantity(Long memberId, Long productId, int quantity) {
		return write(() -> jpaCartItemRepository.changeQuantity(
			memberId, productId, quantity, LocalDateTime.now())) > 0;
	}

	@Override
	public void deleteAll(Long memberId, Collection<Long> productIds) {
		write(() -> jpaCartItemRepository.deleteAll(memberId, productIds));
	}

	@Override
	public void delete(CartItem cartItem) {
		jpaCartItemRepository.delete(cartItem);
	}

	/**
	 * 다시 하면 계약의 답이 나오는 것만 도메인 예외로 바꾼다. 락 대기 시간 초과는 한 번에 수십 초를 기다려 다시 하지
	 * 않으므로 그대로 올린다.
	 */
	private static int write(IntSupplier statement) {
		try {
			return statement.getAsInt();
		} catch (DataAccessException ex) {
			if (isAlreadyInCart(ex) || isDeadlock(ex)) {
				throw new CartChangedConcurrentlyException(ex);
			}
			throw ex;
		}
	}

	private static boolean isAlreadyInCart(DataAccessException ex) {
		return ex.getCause() instanceof ConstraintViolationException cause
			&& cause.getConstraintName() != null
			&& cause.getConstraintName().toLowerCase().contains(UK_MEMBER_PRODUCT);
	}

	private static boolean isDeadlock(DataAccessException ex) {
		return ex.getRootCause() instanceof SQLException cause && cause.getErrorCode() == MYSQL_DEADLOCK;
	}
}
