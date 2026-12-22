package com.commerce.cart.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.commerce.cart.domain.CartItem;

public interface JpaCartItemRepository extends JpaRepository<CartItem, Long> {

	Optional<CartItem> findByMemberIdAndProductId(Long memberId, Long productId);

	List<CartItem> findAllByMemberIdOrderByCreatedAtDescIdDesc(Long memberId);

	int countByMemberId(Long memberId);

	/**
	 * {@link #deleteAll}과 힌트를 함께 둔다. 힌트가 없으면 작은 테이블에서 잠그는 순서가 달라져 결제 완료가 데드락으로
	 * 롤백될 수 있다.
	 */
	@Query(nativeQuery = true, value = """
		SELECT /*+ INDEX(tbl_cart_item uk_cart_item_member_product) */ *
		FROM tbl_cart_item
		WHERE member_id = :memberId AND product_id IN (:productIds)
		ORDER BY product_id
		FOR UPDATE
		""")
	List<CartItem> findAllByMemberIdAndProductIdInForUpdate(
		@Param("memberId") Long memberId,
		@Param("productIds") Collection<Long> productIds
	);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
		update CartItem c
		set c.quantity = c.quantity + :delta,
			c.updatedAt = :now
		where c.memberId = :memberId
		and c.productId = :productId
		and c.quantity + :delta <= :maxQuantity
		""")
	int addQuantity(
		@Param("memberId") Long memberId,
		@Param("productId") Long productId,
		@Param("delta") int delta,
		@Param("maxQuantity") int maxQuantity,
		@Param("now") LocalDateTime now
	);

	/**
	 * 반복 읽기에서 센 행과 그 사이 빈 구간을 커밋까지 잠가, 겹친 담기가 앞 담기의 커밋을 기다린 뒤 최신 개수로 판단한다.
	 * 상품 수를 서브쿼리로 세지 않는 것은 MySQL이 넣는 테이블을 서브쿼리에서 읽는 것을 허용하지 않는다고 적기 때문이다.
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query(nativeQuery = true, value = """
		INSERT INTO tbl_cart_item (member_id, product_id, quantity, created_at, updated_at)
		SELECT :memberId, :productId, :quantity, :now, :now
		FROM tbl_cart_item c
		WHERE c.member_id = :memberId
		HAVING COUNT(*) < :maxItems OR SUM(c.product_id = :productId) > 0
		""")
	int insertIfNotFull(
		@Param("memberId") Long memberId,
		@Param("productId") Long productId,
		@Param("quantity") int quantity,
		@Param("maxItems") int maxItems,
		@Param("now") LocalDateTime now
	);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
		update CartItem c
		set c.quantity = :quantity,
			c.updatedAt = :now
		where c.memberId = :memberId
		and c.productId = :productId
		""")
	int changeQuantity(
		@Param("memberId") Long memberId,
		@Param("productId") Long productId,
		@Param("quantity") int quantity,
		@Param("now") LocalDateTime now
	);

	/**
	 * {@link #findAllByMemberIdAndProductIdInForUpdate}와 힌트를 함께 둔다. 힌트가 없으면 작은 테이블에서 잠그는 순서가
	 * 달라져 결제 완료가 데드락으로 롤백될 수 있다.
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query(nativeQuery = true, value = """
		DELETE /*+ INDEX(tbl_cart_item uk_cart_item_member_product) */ FROM tbl_cart_item
		WHERE member_id = :memberId AND product_id IN (:productIds)
		""")
	int deleteAll(
		@Param("memberId") Long memberId,
		@Param("productIds") Collection<Long> productIds
	);
}
