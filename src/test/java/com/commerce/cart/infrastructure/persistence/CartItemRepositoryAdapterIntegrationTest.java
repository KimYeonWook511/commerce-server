package com.commerce.cart.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 조건이 담긴 장바구니 쓰기 문장을 실제 MySQL에서 본다. 새 상품을 넣는 문장은 MySQL 문법이다 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({PersistenceCleanupTestSupport.class, CartPersistenceTestSupport.class})
class CartItemRepositoryAdapterIntegrationTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long OTHER_MEMBER_ID = 2L;
	private static final Long PRODUCT_ID = 100L;
	private static final LocalDateTime OLD = LocalDateTime.of(2026, 1, 1, 10, 0);

	@Autowired
	private CartItemRepository cartItemRepository;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(cartPersistence);
	}

	@DisplayName("빈 장바구니에 새 상품을 넣으면 담은 때와 바뀐 때가 함께 정해진다")
	@Test
	void insertIfNotFull_whenCartEmpty_insertsWithTimes() {
		LocalDateTime before = LocalDateTime.now().minusSeconds(1);

		assertThat(insert(MEMBER_ID, PRODUCT_ID, 3)).isTrue();

		CartItem saved = only(MEMBER_ID);
		assertThat(saved.getProductId()).isEqualTo(PRODUCT_ID);
		assertThat(saved.getQuantity()).isEqualTo(3);
		assertThat(saved.getCreatedAt()).isAfter(before).isEqualTo(saved.getUpdatedAt());
	}

	@DisplayName("상품이 19개면 새 상품이 들어가고 20개면 들어가지 않는다")
	@Test
	void insertIfNotFull_whenCrossingLimit_insertsOnlyBelowTwenty() {
		fill(MEMBER_ID, 19);

		assertThat(insert(MEMBER_ID, 1000L, 1)).isTrue();
		assertThat(insert(MEMBER_ID, 1001L, 1)).isFalse();

		assertThat(cartItemRepository.countByMemberId(MEMBER_ID)).isEqualTo(20);
		assertThat(quantities(MEMBER_ID)).containsKey(1000L).doesNotContainKey(1001L);
	}

	@DisplayName("다른 회원의 상품 수는 상한과 상품 수에 들어가지 않는다")
	@Test
	void insertIfNotFull_whenOtherMemberCartFull_inserts() {
		fill(OTHER_MEMBER_ID, 20);

		assertThat(insert(MEMBER_ID, PRODUCT_ID, 1)).isTrue();

		assertThat(cartItemRepository.countByMemberId(MEMBER_ID)).isEqualTo(1);
		assertThat(cartItemRepository.countByMemberId(OTHER_MEMBER_ID)).isEqualTo(20);
	}

	@DisplayName("그 상품이 이미 있으면 가득 찬 장바구니에서도 가득 찼다고 답하지 않고 겹쳐서 졌다고 알린다")
	@Test
	void insertIfNotFull_whenProductAlreadyInFullCart_throwsChangedConcurrently() {
		fill(MEMBER_ID, 20);

		assertThatThrownBy(() -> insert(MEMBER_ID, 1L, 5)).isInstanceOf(CartChangedConcurrentlyException.class);

		assertThat(quantities(MEMBER_ID)).hasSize(20).contains(entry(1L, 1));
	}

	@DisplayName("더한 수량이 99 이하일 때만 더하고, 담은 때는 그대로 둔 채 바뀐 때만 옮긴다")
	@Test
	void addQuantity_whenCrossingMax_addsOnlyWithinLimit() {
		CartItem item = cartPersistence.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 97));
		cartPersistence.moveCreatedAt(item.getId(), OLD);

		assertThat(write(() -> cartItemRepository.addQuantity(MEMBER_ID, PRODUCT_ID, 3))).isFalse();
		assertThat(only(MEMBER_ID).getQuantity()).isEqualTo(97);
		assertThat(write(() -> cartItemRepository.addQuantity(MEMBER_ID, PRODUCT_ID, 2))).isTrue();

		CartItem added = only(MEMBER_ID);
		assertThat(added.getQuantity()).isEqualTo(99);
		assertThat(added.getCreatedAt()).isEqualTo(OLD);
		assertThat(added.getUpdatedAt()).isAfter(item.getUpdatedAt());
	}

	@DisplayName("없는 상품은 수량을 더하거나 바꾸지 않고, 있는 상품은 그 회원의 그 상품만 바꾼다")
	@Test
	void changeQuantity_changesOnlyThatItem() {
		CartItem item = cartPersistence.save(CartItem.create(MEMBER_ID, PRODUCT_ID, 5));
		cartPersistence.moveCreatedAt(item.getId(), OLD);
		cartPersistence.save(CartItem.create(MEMBER_ID, 200L, 5));
		cartPersistence.save(CartItem.create(OTHER_MEMBER_ID, PRODUCT_ID, 5));

		assertThat(write(() -> cartItemRepository.addQuantity(MEMBER_ID, 300L, 1))).isFalse();
		assertThat(write(() -> cartItemRepository.changeQuantity(MEMBER_ID, 300L, 2))).isFalse();
		assertThat(write(() -> cartItemRepository.changeQuantity(MEMBER_ID, PRODUCT_ID, 2))).isTrue();

		assertThat(quantities(MEMBER_ID)).containsOnly(entry(PRODUCT_ID, 2), entry(200L, 5));
		assertThat(quantities(OTHER_MEMBER_ID)).containsOnly(entry(PRODUCT_ID, 5));
		assertThat(cartPersistence.findById(item.getId()).orElseThrow().getCreatedAt()).isEqualTo(OLD);
	}

	@DisplayName("삭제는 그 회원의 그 상품들만 지우고 없는 번호는 건너뛴다")
	@Test
	void deleteAll_deletesOnlyGivenItemsOfMember() {
		fill(MEMBER_ID, 3);
		fill(OTHER_MEMBER_ID, 3);

		write(() -> {
			cartItemRepository.deleteAll(MEMBER_ID, List.of(1L, 3L, 999L));
			return null;
		});

		assertThat(quantities(MEMBER_ID)).containsOnlyKeys(2L);
		assertThat(quantities(OTHER_MEMBER_ID)).containsOnlyKeys(1L, 2L, 3L);
	}

	private boolean insert(Long memberId, Long productId, int quantity) {
		return write(() -> cartItemRepository.insertIfNotFull(CartItem.create(memberId, productId, quantity)));
	}

	private <T> T write(Supplier<T> statement) {
		return transactionTemplate.execute(status -> statement.get());
	}

	/** 상품 번호 1부터 하나씩 담는다 */
	private void fill(Long memberId, int count) {
		LongStream.rangeClosed(1, count).forEach(
			productId -> cartPersistence.save(CartItem.create(memberId, productId, 1)));
	}

	private CartItem only(Long memberId) {
		List<CartItem> items = cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(memberId);
		assertThat(items).hasSize(1);
		return items.getFirst();
	}

	private Map<Long, Integer> quantities(Long memberId) {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(memberId).stream()
			.collect(Collectors.toMap(CartItem::getProductId, CartItem::getQuantity));
	}
}
