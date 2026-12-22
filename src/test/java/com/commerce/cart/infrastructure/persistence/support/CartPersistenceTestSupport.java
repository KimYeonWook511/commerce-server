package com.commerce.cart.infrastructure.persistence.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.infrastructure.persistence.JpaCartItemRepository;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;
import com.commerce.support.TestcontainersSupport;

import lombok.RequiredArgsConstructor;

@TestComponent
@RequiredArgsConstructor
public class CartPersistenceTestSupport implements PersistenceTestSupport {

	private static final String CART_LOCK_WAITS = """
		select count(*)
		from performance_schema.data_lock_waits w
		join performance_schema.data_locks l on l.engine_lock_id = w.requesting_engine_lock_id
		where l.object_name = 'tbl_cart_item'
		""";

	private static final String SKIP_IF_LOCKED = """
		select id from tbl_cart_item where member_id = ? and product_id = ? for update skip locked
		""";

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

	/** 장바구니 행의 잠금을 기다리는 트랜잭션이 있는지 MySQL의 잠금 대기 정보로 본다 */
	public boolean hasLockWaiter() {
		try (Connection root = TestcontainersSupport.openMySqlRootConnection();
			 Statement statement = root.createStatement();
			 ResultSet resultSet = statement.executeQuery(CART_LOCK_WAITS)) {
			return resultSet.next() && resultSet.getLong(1) > 0;
		} catch (SQLException ex) {
			throw new IllegalStateException("잠금 대기 정보를 읽지 못했다", ex);
		}
	}

	/** 장바구니에 있는 이 상품들 가운데 다른 트랜잭션이 행을 잠근 것. 한 행씩 따로 잠가 보고 바로 푼다 */
	public List<Long> findLockedProductIds(Long memberId, Collection<Long> productIds) {
		List<Long> locked = new ArrayList<>();
		try (Connection root = TestcontainersSupport.openMySqlRootConnection();
			 PreparedStatement statement = root.prepareStatement(SKIP_IF_LOCKED)) {
			for (Long productId : productIds) {
				statement.setLong(1, memberId);
				statement.setLong(2, productId);
				try (ResultSet resultSet = statement.executeQuery()) {
					if (!resultSet.next()) {
						locked.add(productId);
					}
				}
			}
			return locked;
		} catch (SQLException ex) {
			throw new IllegalStateException("장바구니 행이 잠겼는지 보지 못했다", ex);
		}
	}
}
