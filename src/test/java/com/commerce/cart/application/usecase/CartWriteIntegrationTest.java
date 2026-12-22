package com.commerce.cart.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 담기·수량 변경·삭제를 유스케이스부터 실제 MySQL까지 부르고, 거부된 뒤에는 장바구니를 다시 조회해 그대로인지 본다 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class
})
class CartWriteIntegrationTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long OTHER_MEMBER_ID = 2L;
	private static final int PRICE = 10_000;
	private static final int PLENTY = 1_000;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemsUseCase removeCartItemsUseCase;

	@Autowired
	private CartService cartService;

	@Autowired
	private ProductService productService;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(cartPersistence, stockPersistence, productPersistence);
	}

	// ── 담기 ──

	@DisplayName("빈 장바구니에 2개를 담으면 수량 2와 상품 수 1을 받고, 3개를 더 담으면 수량 5에 상품 수는 그대로 1이다")
	@Test
	void add_whenAddedTwice_sumsQuantityOnOneItem() {
		Long shirt = product("shirt", PLENTY);

		assertSummary(add(MEMBER_ID, shirt, 2), shirt, 2, 1);
		assertThat(cart(MEMBER_ID)).containsExactlyEntriesOf(Map.of(shirt, 2));

		assertSummary(add(MEMBER_ID, shirt, 3), shirt, 5, 1);
		assertThat(cart(MEMBER_ID)).containsExactlyEntriesOf(Map.of(shirt, 5));
	}

	@DisplayName("더한 수량이 99면 담기고 100이면 CART_QUANTITY_OUT_OF_RANGE이고 수량이 그대로다")
	@Test
	void add_whenSumCrossesMax_acceptsNinetyNineAndRejectsHundred() {
		Long shirt = product("shirt", PLENTY);
		put(MEMBER_ID, shirt, 98);

		assertRejected(() -> add(MEMBER_ID, shirt, 2), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).containsEntry(shirt, 98);

		assertSummary(add(MEMBER_ID, shirt, 1), shirt, 99, 1);
	}

	@DisplayName("빈 장바구니에 0개나 100개는 CART_QUANTITY_OUT_OF_RANGE이고 1개와 99개는 담긴다")
	@Test
	void add_whenEmptyCart_acceptsOnlyQuantityInRange() {
		Long shirt = product("shirt", PLENTY);
		Long pants = product("pants", PLENTY);

		assertRejected(() -> add(MEMBER_ID, shirt, 0), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertRejected(() -> add(MEMBER_ID, shirt, 100), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).isEmpty();

		assertSummary(add(MEMBER_ID, shirt, 1), shirt, 1, 1);
		assertSummary(add(MEMBER_ID, pants, 99), pants, 99, 2);
	}

	@DisplayName("판매 상태가 품절이거나 재고가 0이거나 재고 정보가 없는 상품은 CART_PRODUCT_SOLD_OUT이고 담기지 않는다")
	@Test
	void add_whenProductShownSoldOut_rejects() {
		Long soldOut = product("sold out", PLENTY, ProductStatus.SOLD_OUT);
		Long zeroStock = product("zero stock", 0);
		Long noStockRow = productWithoutStock("no stock row", ProductStatus.ON_SALE);

		for (Long productId : List.of(soldOut, zeroStock, noStockRow)) {
			assertRejected(() -> add(MEMBER_ID, productId, 1), CartErrorCode.CART_PRODUCT_SOLD_OUT);
		}
		assertThat(cart(MEMBER_ID)).isEmpty();
	}

	@DisplayName("판매 중지·삭제된 상품과 없는 상품 번호는 재고가 0이어도 CART_PRODUCT_NOT_FOR_SALE이고 담기지 않는다")
	@Test
	void add_whenProductNotForSale_rejects() {
		Long stopped = product("stopped", PLENTY, ProductStatus.STOPPED);
		Long stoppedWithoutStock = product("stopped without stock", 0, ProductStatus.STOPPED);
		Long deleted = product("deleted", PLENTY);
		Long deletedWithoutStock = product("deleted without stock", 0);
		productService.deleteProduct(deleted);
		productService.deleteProduct(deletedWithoutStock);
		Long unknown = deletedWithoutStock + 1_000_000;

		for (Long productId : List.of(stopped, stoppedWithoutStock, deleted, deletedWithoutStock, unknown)) {
			assertRejected(() -> add(MEMBER_ID, productId, 1), CartErrorCode.CART_PRODUCT_NOT_FOR_SALE);
		}
		assertThat(cart(MEMBER_ID)).isEmpty();
	}

	@DisplayName("장바구니에 있던 상품이 판매 종료되면 더 담기지 않고 수량이 그대로다")
	@Test
	void add_whenCartItemDiscontinued_rejectsAndKeepsQuantity() {
		Long stopped = product("stopped", PLENTY);
		Long deleted = product("deleted", PLENTY);
		put(MEMBER_ID, stopped, 2);
		put(MEMBER_ID, deleted, 3);
		changeStatus(stopped, "stopped", ProductStatus.STOPPED);
		productService.deleteProduct(deleted);

		assertRejected(() -> add(MEMBER_ID, stopped, 1), CartErrorCode.CART_PRODUCT_NOT_FOR_SALE);
		assertRejected(() -> add(MEMBER_ID, deleted, 1), CartErrorCode.CART_PRODUCT_NOT_FOR_SALE);

		assertThat(cart(MEMBER_ID)).containsEntry(stopped, 2).containsEntry(deleted, 3);
	}

	@DisplayName("재고 3개인 상품을 5개 담아도 담기고, 조회에 재고 부족과 재고 수량 3이 온다")
	@Test
	void add_whenQuantityExceedsStock_addsAndShowsInsufficientStock() {
		Long shirt = product("shirt", 3);

		assertSummary(add(MEMBER_ID, shirt, 5), shirt, 5, 1);

		assertThat(cartService.getMyCart(MEMBER_ID).getItems())
			.extracting(CartItemResult::getQuantity, CartItemResult::getAvailability, CartItemResult::getStockQuantity)
			.containsExactly(tuple(5, CartItemAvailability.INSUFFICIENT_STOCK, 3));
	}

	@DisplayName("상품이 20개면 새 상품은 CART_FULL이고 그대로이며, 있는 상품은 수량이 더해진다")
	@Test
	void add_whenCartFull_rejectsNewButAddsExisting() {
		List<Long> products = fill(MEMBER_ID, 20);
		Long another = product("another", PLENTY);
		Map<Long, Integer> before = cart(MEMBER_ID);

		assertRejected(() -> add(MEMBER_ID, another, 1), CartErrorCode.CART_FULL);
		assertThat(cart(MEMBER_ID)).isEqualTo(before);

		assertSummary(add(MEMBER_ID, products.getFirst(), 2), products.getFirst(), 3, 20);
	}

	@DisplayName("이미 25개인 장바구니는 그대로 조회되고, 20개로 줄여도 새 상품이 거부되며 19개로 줄이면 담긴다")
	@Test
	void add_whenCartAlreadyOverLimit_acceptsOnlyAfterBelowTwenty() {
		List<Long> products = fill(MEMBER_ID, 25);
		Long another = product("another", PLENTY);
		assertThat(cartService.getMyCart(MEMBER_ID).getItemCount()).isEqualTo(25);

		assertThat(remove(MEMBER_ID, products.subList(0, 5))).isEqualTo(20);
		assertRejected(() -> add(MEMBER_ID, another, 1), CartErrorCode.CART_FULL);

		assertThat(remove(MEMBER_ID, products.subList(5, 6))).isEqualTo(19);
		assertSummary(add(MEMBER_ID, another, 1), another, 1, 20);
	}

	@DisplayName("다시 담거나 수량을 바꿔도 담은 순서가 바뀌지 않고, 지웠다가 다시 담은 상품은 맨 앞에 온다")
	@Test
	void add_keepsPositionOfExistingItemAndMovesReaddedItemToFront() {
		Long shirt = product("shirt", PLENTY);
		Long pants = product("pants", PLENTY);
		Long blazer = product("blazer", PLENTY);
		add(MEMBER_ID, shirt, 1);
		add(MEMBER_ID, pants, 1);
		add(MEMBER_ID, blazer, 1);

		add(MEMBER_ID, shirt, 1);
		updateCartItemQuantityUseCase.update(MEMBER_ID, pants, 4);
		assertThat(cart(MEMBER_ID).keySet()).containsExactly(blazer, pants, shirt);

		remove(MEMBER_ID, List.of(shirt));
		add(MEMBER_ID, shirt, 1);
		assertThat(cart(MEMBER_ID).keySet()).containsExactly(shirt, blazer, pants);
	}

	@DisplayName("품절은 가득 찬 것과 더한 수량이 넘는 것보다 먼저 답한다")
	@Test
	void add_whenSoldOutAndOtherViolation_answersSoldOut() {
		fill(MEMBER_ID, 20);
		Long soldOutNew = product("sold out new", 0);
		assertRejected(() -> add(MEMBER_ID, soldOutNew, 1), CartErrorCode.CART_PRODUCT_SOLD_OUT);

		Long shirt = product("shirt", PLENTY);
		put(OTHER_MEMBER_ID, shirt, 98);
		changeStatus(shirt, "shirt", ProductStatus.SOLD_OUT);
		assertRejected(() -> add(OTHER_MEMBER_ID, shirt, 2), CartErrorCode.CART_PRODUCT_SOLD_OUT);
		assertThat(cart(OTHER_MEMBER_ID)).containsEntry(shirt, 98);
	}

	// ── 수량 변경 ──

	@DisplayName("5개를 2개로 바꾸면 수량 2와 상품 수를 받고, 0과 100은 CART_QUANTITY_OUT_OF_RANGE이고 그대로다")
	@Test
	void update_changesQuantityOnlyInRange() {
		Long shirt = product("shirt", PLENTY);
		put(MEMBER_ID, shirt, 5);
		put(MEMBER_ID, product("pants", PLENTY), 1);

		assertRejected(() -> update(shirt, 0), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertRejected(() -> update(shirt, 100), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).containsEntry(shirt, 5);

		assertSummary(update(shirt, 2), shirt, 2, 2);
		assertThat(cart(MEMBER_ID)).containsEntry(shirt, 2);
	}

	@DisplayName("판매 종료 상품의 수량도, 재고보다 큰 수량으로도 바뀐다")
	@Test
	void update_whenDiscontinuedOrAboveStock_changesQuantity() {
		Long stopped = product("stopped", PLENTY, ProductStatus.STOPPED);
		Long shirt = product("shirt", 3);
		put(MEMBER_ID, stopped, 5);
		put(MEMBER_ID, shirt, 1);

		assertSummary(update(stopped, 2), stopped, 2, 2);
		assertSummary(update(shirt, 10), shirt, 10, 2);
	}

	@DisplayName("장바구니에 없는 상품의 수량 변경은 담은 적 없는 회원도 CART_ITEM_NOT_FOUND이고, 수량이 틀렸으면 수량으로 답한다")
	@Test
	void update_whenNotInCart_rejects() {
		Long shirt = product("shirt", PLENTY);
		Long pants = product("pants", PLENTY);
		assertRejected(() -> update(pants, 2), CartErrorCode.CART_ITEM_NOT_FOUND);
		assertThat(cart(MEMBER_ID)).isEmpty();

		put(MEMBER_ID, shirt, 5);
		assertRejected(() -> update(pants, 2), CartErrorCode.CART_ITEM_NOT_FOUND);
		assertRejected(() -> update(pants, 0), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).containsExactlyEntriesOf(Map.of(shirt, 5));
	}

	// ── 삭제 ──

	@DisplayName("셋 가운데 둘을 지우면 하나만 남고, 장바구니에 없는 번호가 섞여도 같다")
	@ParameterizedTest(name = "없는 번호를 섞음: {0}")
	@ValueSource(booleans = {false, true})
	void remove_whenSeveralItems_removesOnlyGiven(boolean withUnknown) {
		List<Long> products = fill(MEMBER_ID, 3);
		List<Long> targets = new ArrayList<>(products.subList(0, 2));
		if (withUnknown) {
			targets.add(products.getLast() + 1_000_000);
		}

		assertThat(remove(MEMBER_ID, targets)).isEqualTo(1);
		assertThat(cart(MEMBER_ID)).containsOnlyKeys(products.get(2));
	}

	@DisplayName("25개를 한 번에 모두 지운다")
	@Test
	void remove_whenOverLimitCart_removesAllAtOnce() {
		List<Long> products = fill(MEMBER_ID, 25);

		assertThat(remove(MEMBER_ID, products)).isZero();
		assertThat(cart(MEMBER_ID)).isEmpty();
	}

	@DisplayName("장바구니를 조회한 뒤 상품을 지우면 다음 조회에 그 상품이 없다")
	@Test
	void remove_afterQuery_disappearsFromNextQuery() {
		Long shirt = product("shirt", PLENTY);
		put(MEMBER_ID, shirt, 1);
		assertThat(cart(MEMBER_ID)).containsKey(shirt);

		remove(MEMBER_ID, List.of(shirt));

		assertThat(cart(MEMBER_ID)).isEmpty();
	}

	// ── 다른 회원의 장바구니 ──

	@DisplayName("다른 회원이 같은 상품 번호로 담거나 바꾸거나 지워도 내 장바구니는 그대로다")
	@Test
	void write_whenOtherMemberUsesSameProducts_keepsMyCart() {
		Long shirt = product("shirt", PLENTY);
		Long pants = product("pants", PLENTY);
		put(MEMBER_ID, shirt, 2);
		put(MEMBER_ID, pants, 3);
		put(OTHER_MEMBER_ID, shirt, 1);

		assertSummary(add(OTHER_MEMBER_ID, shirt, 4), shirt, 5, 1);
		assertRejected(() -> updateCartItemQuantityUseCase.update(OTHER_MEMBER_ID, pants, 9),
			CartErrorCode.CART_ITEM_NOT_FOUND);
		assertThat(remove(OTHER_MEMBER_ID, List.of(shirt, pants))).isZero();

		assertThat(cart(MEMBER_ID)).containsOnly(Map.entry(shirt, 2), Map.entry(pants, 3));
	}

	@DisplayName("다른 회원의 장바구니가 가득 찼어도 새 상품이 담기고, 담기·수량 변경·삭제의 상품 수는 내 것만 센다")
	@Test
	void write_whenOtherMemberCartFull_countsOnlyMyItems() {
		List<Long> products = fill(OTHER_MEMBER_ID, 20);
		Long shirt = product("shirt", PLENTY);
		Long pants = product("pants", PLENTY);

		assertSummary(add(MEMBER_ID, shirt, 1), shirt, 1, 1);
		assertSummary(add(MEMBER_ID, pants, 1), pants, 1, 2);
		assertSummary(update(shirt, 3), shirt, 3, 2);
		assertThat(remove(MEMBER_ID, List.of(shirt, products.getFirst()))).isEqualTo(1);

		assertThat(cartService.getMyCart(OTHER_MEMBER_ID).getItemCount()).isEqualTo(20);
	}

	// ── 헬퍼 ──

	private CartItemSummaryResult add(Long memberId, Long productId, int quantity) {
		return addCartItemUseCase.add(
			CartItemAddCommand.builder().memberId(memberId).productId(productId).quantity(quantity).build());
	}

	private CartItemSummaryResult update(Long productId, int quantity) {
		return updateCartItemQuantityUseCase.update(MEMBER_ID, productId, quantity);
	}

	private int remove(Long memberId, List<Long> productIds) {
		return removeCartItemsUseCase.remove(memberId, productIds).getItemCount();
	}

	private static void assertSummary(CartItemSummaryResult result, Long productId, int quantity, int itemCount) {
		assertThat(result)
			.returns(productId, CartItemSummaryResult::getProductId)
			.returns(quantity, CartItemSummaryResult::getQuantity)
			.returns(itemCount, CartItemSummaryResult::getItemCount);
	}

	private static void assertRejected(ThrowingCallable call, CartErrorCode expected) {
		assertThatThrownBy(call).isInstanceOfSatisfying(CartException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	/** 조회 API가 주는 순서 그대로 상품 번호와 수량을 담는다 */
	private Map<Long, Integer> cart(Long memberId) {
		CartResult result = cartService.getMyCart(memberId);
		Map<Long, Integer> quantities = new LinkedHashMap<>();
		result.getItems().forEach(item -> quantities.put(item.getProductId(), item.getQuantity()));
		return quantities;
	}

	private List<Long> fill(Long memberId, int count) {
		List<Long> productIds = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			Long productId = product("filler-" + i, PLENTY);
			put(memberId, productId, 1);
			productIds.add(productId);
		}
		return productIds;
	}

	private void put(Long memberId, Long productId, int quantity) {
		cartPersistence.save(CartItem.create(memberId, productId, quantity));
	}

	private Long product(String name, int stockQuantity) {
		return product(name, stockQuantity, ProductStatus.ON_SALE);
	}

	private Long product(String name, int stockQuantity, ProductStatus status) {
		Long productId = productWithoutStock(name, status);
		stockPersistence.save(Stock.create(productId, stockQuantity));
		return productId;
	}

	private Long productWithoutStock(String name, ProductStatus status) {
		return productPersistence.save(Product.create(name, PRICE, null, null, status)).getId();
	}

	private void changeStatus(Long productId, String name, ProductStatus status) {
		productService.updateProduct(productId,
			ProductWriteCommand.builder().name(name).price(PRICE).status(status).build());
	}
}
