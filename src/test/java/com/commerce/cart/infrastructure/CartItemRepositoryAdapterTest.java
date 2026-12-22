package com.commerce.cart.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.common.jpa.JpaConfig;

import jakarta.persistence.EntityManager;
import com.commerce.cart.infrastructure.persistence.CartItemRepositoryAdapter;

@DataJpaTest
@Import({JpaConfig.class, CartItemRepositoryAdapter.class})
@ActiveProfiles("test")
class CartItemRepositoryAdapterTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long OTHER_MEMBER_ID = 2L;
	private static final Long PRODUCT_ID = 100L;
	private static final Long OTHER_PRODUCT_ID = 200L;

	@Autowired
	private CartItemRepository cartItemRepository;

	@Autowired
	private EntityManager entityManager;

	@DisplayName("save 후 findByMemberIdAndProductId로 같은 항목을 조회한다")
	@Test
	void save_thenFindByMemberIdAndProductId_returnsSavedItem() {
		// given
		CartItem saved = cartItemRepository.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 3));
		entityManager.flush();
		entityManager.clear();

		// when
		Optional<CartItem> found = cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID);

		// then
		assertThat(found).isPresent();
		assertThat(found.get().getId()).isEqualTo(saved.getId());
		assertThat(found.get().getQuantity()).isEqualTo(3);
	}

	@DisplayName("findAllByMemberIdOrderByCreatedAtDescIdDesc는 다른 회원의 cart 항목을 제외한다")
	@Test
	void findAllByMemberIdOrderByCreatedAtDescIdDesc_whenOtherMemberHasItems_excludesOtherMembers() {
		// given
		CartItem mine = cartItemRepository.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 1));
		cartItemRepository.save(CartItem.create(MEMBER_ID, OTHER_PRODUCT_ID, 2));
		cartItemRepository.save(CartItem.create(OTHER_MEMBER_ID, PRODUCT_ID, 5));
		entityManager.flush();
		entityManager.clear();

		// when
		List<CartItem> results = cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(MEMBER_ID);

		// then
		assertThat(results).hasSize(2);
		assertThat(results)
			.extracting(CartItem::getMemberId)
			.containsOnly(MEMBER_ID);
		assertThat(results)
			.extracting(CartItem::getProductId)
			.containsExactlyInAnyOrder(PRODUCT_ID, OTHER_PRODUCT_ID);
		assertThat(results)
			.extracting(CartItem::getId)
			.contains(mine.getId());
	}

	@DisplayName("장바구니 상품은 담은 때가 늦은 것부터 오고, 담은 때가 같으면 늦게 저장된 것부터 온다")
	@Test
	void findAllByMemberIdOrderByCreatedAtDescIdDesc_sortsByCreatedAtDescThenIdDesc() {
		// given
		CartItem latest = cartItemRepository.save(CartItem.create(MEMBER_ID, 100L, 1));
		CartItem sameTimeEarlier = cartItemRepository.save(CartItem.create(MEMBER_ID, 200L, 1));
		CartItem sameTimeLater = cartItemRepository.save(CartItem.create(MEMBER_ID, 300L, 1));
		CartItem oldest = cartItemRepository.save(CartItem.create(MEMBER_ID, 400L, 1));
		entityManager.flush();
		LocalDateTime base = LocalDateTime.of(2026, 12, 1, 10, 0);
		moveCreatedAt(latest, base.plusMinutes(2));
		moveCreatedAt(sameTimeEarlier, base.plusMinutes(1));
		moveCreatedAt(sameTimeLater, base.plusMinutes(1));
		moveCreatedAt(oldest, base);
		entityManager.clear();

		// when
		List<CartItem> results = cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(MEMBER_ID);

		// then
		assertThat(results).extracting(CartItem::getId)
			.containsExactly(latest.getId(), sameTimeLater.getId(), sameTimeEarlier.getId(), oldest.getId());
	}

	@DisplayName("같은 (memberId, productId)로 두 번 저장하면 UNIQUE 위반으로 예외가 발생한다")
	@Test
	void save_whenDuplicateMemberAndProduct_throwsDataIntegrityViolation() {
		// given
		cartItemRepository.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 1));
		entityManager.flush();

		// when & then
		assertThatThrownBy(() -> {
			cartItemRepository.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 2));
			entityManager.flush();
		}).isInstanceOf(DataIntegrityViolationException.class);
	}

	@DisplayName("delete(entity)는 해당 entity만 삭제하고 다른 회원/상품 항목은 보존한다")
	@Test
	void delete_whenEntityProvided_removesSingleItem() {
		// given
		CartItem mine = cartItemRepository.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 1));
		cartItemRepository.save(CartItem.create(MEMBER_ID, OTHER_PRODUCT_ID, 2));
		cartItemRepository.save(CartItem.create(OTHER_MEMBER_ID, PRODUCT_ID, 3));
		entityManager.flush();

		// when
		cartItemRepository.delete(mine);
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID)).isEmpty();
		assertThat(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, OTHER_PRODUCT_ID)).isPresent();
		assertThat(cartItemRepository.findByMemberIdAndProductId(OTHER_MEMBER_ID, PRODUCT_ID)).isPresent();
	}

	/** 담은 때는 감사 컬럼이라 엔티티로는 바뀌지 않는다 */
	private void moveCreatedAt(CartItem cartItem, LocalDateTime createdAt) {
		entityManager.createNativeQuery("UPDATE tbl_cart_item SET created_at = :createdAt WHERE id = :id")
			.setParameter("createdAt", createdAt)
			.setParameter("id", cartItem.getId())
			.executeUpdate();
	}
}
