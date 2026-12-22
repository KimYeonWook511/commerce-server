package com.commerce.cart.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.infrastructure.persistence.JpaCartItemRepository;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

import lombok.RequiredArgsConstructor;

@TestComponent
@RequiredArgsConstructor
public class CartPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaCartItemRepository cartItemRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.CART;
	}

	@Override
	public void deleteAllInBatch() {
		cartItemRepository.deleteAllInBatch();
	}

	public CartItem save(CartItem cartItem) {
		return cartItemRepository.save(cartItem);
	}

	public CartItem saveAndFlush(CartItem cartItem) {
		return cartItemRepository.saveAndFlush(cartItem);
	}

	public Optional<CartItem> findById(Long id) {
		return cartItemRepository.findById(id);
	}

	public List<CartItem> findAllByMemberIdOrderByCreatedAtDesc(Long memberId) {
		return cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(memberId);
	}

	public long count() {
		return cartItemRepository.count();
	}

	/** 담은 때를 옮긴다. 감사 컬럼이라 엔티티로는 바꿀 수 없어 행을 직접 고친다 */
	public void moveCreatedAt(Long cartItemId, LocalDateTime createdAt) {
		jdbcTemplate.update("UPDATE tbl_cart_item SET created_at = ? WHERE id = ?", createdAt, cartItemId);
	}
}
