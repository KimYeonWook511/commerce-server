package com.commerce.cart.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDateTime;
import java.util.List;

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

import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 장바구니 조회를 실제 MySQL 위에서 부른다. 상품·재고·주문의 변경은 그 일을 하는 실제 서비스로 커밋한다 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class
})
class CartServiceIntegrationTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long OTHER_MEMBER_ID = 2L;
	private static final int PRICE = 10_000;
	private static final String IMAGE_URL = "https://example.com/product.png";
	private static final LocalDateTime BASE_TIME = LocalDateTime.of(2026, 12, 1, 10, 0);

	@Autowired
	private CartService cartService;

	@Autowired
	private ProductService productService;

	@Autowired
	private IncreaseStockService increaseStockService;

	@Autowired
	private DecreaseStockService decreaseStockService;

	@Autowired
	private CreateOrderUseCase createOrderUseCase;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			memberPersistence, orderPersistence, productPersistence, stockPersistence, cartPersistence
		);
	}

	// ── 순서와 값 ──

	@DisplayName("늦게 담은 상품부터 오고 수량이 바뀐 상품의 자리는 그대로이며, 상품마다 지금 값과 장바구니 상품 수를 준다")
	@Test
	void getMyCart_whenEarliestItemQuantityChanged_keepsOrderAndReturnsValues() {
		// given
		Long shirt = product("shirt", 100);
		Long pants = product("pants", 100);
		Long blazer = product("blazer", 100);
		CartItem shirtItem = cartItem(MEMBER_ID, shirt, 7, BASE_TIME);
		cartItem(MEMBER_ID, pants, 1, BASE_TIME.plusMinutes(1));
		cartItem(MEMBER_ID, blazer, 3, BASE_TIME.plusMinutes(2));
		CartItem changed = cartPersistence.findById(shirtItem.getId()).orElseThrow();
		changed.subtractOrdered(2);
		cartPersistence.save(changed);

		// when
		CartResult result = cartService.getMyCart(MEMBER_ID);

		// then
		assertThat(result.getItemCount()).isEqualTo(3);
		assertThat(result.getItems())
			.extracting(CartItemResult::getProductId, CartItemResult::getName, CartItemResult::getImageUrl,
				CartItemResult::getPrice, CartItemResult::getQuantity, CartItemResult::getLineAmount,
				CartItemResult::getAvailability)
			.containsExactly(
				tuple(blazer, "blazer", IMAGE_URL, PRICE, 3, 30_000L, CartItemAvailability.AVAILABLE),
				tuple(pants, "pants", IMAGE_URL, PRICE, 1, 10_000L, CartItemAvailability.AVAILABLE),
				tuple(shirt, "shirt", IMAGE_URL, PRICE, 5, 50_000L, CartItemAvailability.AVAILABLE)
			);
	}

	@DisplayName("담은 때가 같은 상품들은 여러 번 조회해도 같은 순서로 온다")
	@Test
	void getMyCart_whenCreatedAtSame_returnsSameOrderEveryTime() {
		// given
		Long first = product("first", 10);
		Long second = product("second", 10);
		Long third = product("third", 10);
		cartItem(MEMBER_ID, second, 1, BASE_TIME);
		cartItem(MEMBER_ID, third, 1, BASE_TIME);
		cartItem(MEMBER_ID, first, 1, BASE_TIME);

		// when & then
		for (int i = 0; i < 5; i++) {
			assertThat(cartService.getMyCart(MEMBER_ID).getItems()).extracting(CartItemResult::getProductId)
				.containsExactly(first, third, second);
		}
	}

	@DisplayName("담은 뒤 가격이 바뀌면 다음 조회의 가격과 줄 금액이 바뀐 가격으로 온다")
	@Test
	void getMyCart_whenPriceChanged_returnsNewPriceAndLineAmount() {
		// given
		Long shirt = product("shirt", 10);
		cartItem(MEMBER_ID, shirt, 3, BASE_TIME);
		assertThat(onlyItem()).returns(PRICE, CartItemResult::getPrice).returns(30_000L, CartItemResult::getLineAmount);

		// when
		updateProduct(shirt, "shirt", 12_000, ProductStatus.ON_SALE);

		// then
		assertThat(onlyItem()).returns(12_000, CartItemResult::getPrice).returns(36_000L, CartItemResult::getLineAmount);
	}

	// ── 살 수 있는지 ──

	@DisplayName("재고 3개인 상품이 5개 담겨 있으면 재고 부족과 재고 수량 3을 준다")
	@Test
	void getMyCart_whenStockLessThanCartQuantity_returnsInsufficientStockWithQuantity() {
		// given
		cartItem(MEMBER_ID, product("shirt", 3), 5, BASE_TIME);

		// when & then
		assertThat(onlyItem())
			.returns(CartItemAvailability.INSUFFICIENT_STOCK, CartItemResult::getAvailability)
			.returns(3, CartItemResult::getStockQuantity)
			.returns(PRICE, CartItemResult::getPrice)
			.returns(50_000L, CartItemResult::getLineAmount);
	}

	@DisplayName("담긴 뒤 판매 중지되거나 삭제된 상품은 재고가 0이어도 판매 종료이고, 지금 이름과 수량만 오고 가격·사진·줄 금액·재고 수량은 null이다")
	@Test
	void getMyCart_whenProductStoppedOrDeleted_returnsDiscontinuedWithoutPrice() {
		// given
		Long stopped = product("stopped", 10);
		Long deleted = product("deleted", 10);
		Long stoppedWithoutStock = product("stopped without stock", 0);
		cartItem(MEMBER_ID, stopped, 1, BASE_TIME.plusMinutes(2));
		cartItem(MEMBER_ID, deleted, 2, BASE_TIME.plusMinutes(1));
		cartItem(MEMBER_ID, stoppedWithoutStock, 3, BASE_TIME);

		// when
		updateProduct(stopped, "renamed", PRICE, ProductStatus.STOPPED);
		productService.deleteProduct(deleted);
		updateProduct(stoppedWithoutStock, "stopped without stock", PRICE, ProductStatus.STOPPED);

		// then
		CartResult result = cartService.getMyCart(MEMBER_ID);
		assertThat(result.getItemCount()).isEqualTo(3);
		assertThat(result.getItems())
			.extracting(CartItemResult::getProductId, CartItemResult::getName, CartItemResult::getQuantity)
			.containsExactly(
				tuple(stopped, "renamed", 1),
				tuple(deleted, "deleted", 2),
				tuple(stoppedWithoutStock, "stopped without stock", 3)
			);
		assertThat(result.getItems()).allSatisfy(item -> assertThat(item)
			.returns(CartItemAvailability.DISCONTINUED, CartItemResult::getAvailability)
			.returns(null, CartItemResult::getPrice)
			.returns(null, CartItemResult::getImageUrl)
			.returns(null, CartItemResult::getLineAmount)
			.returns(null, CartItemResult::getStockQuantity));
	}

	@DisplayName("판매 상태가 품절이거나 재고가 0이거나 재고 정보가 없으면 품절이고, 가격은 오지만 재고 수량은 null이다")
	@Test
	void getMyCart_whenProductShownSoldOut_returnsSoldOut() {
		// given
		Long soldOutStatus = product("sold out status", 10);
		Long zeroStock = product("zero stock", 2);
		Long noStockRow = productWithoutStock("no stock row");
		cartItem(MEMBER_ID, soldOutStatus, 1, BASE_TIME.plusMinutes(2));
		cartItem(MEMBER_ID, zeroStock, 1, BASE_TIME.plusMinutes(1));
		cartItem(MEMBER_ID, noStockRow, 1, BASE_TIME);

		// when
		updateProduct(soldOutStatus, "sold out status", PRICE, ProductStatus.SOLD_OUT);
		decreaseStockService.decrease(zeroStock, 2);

		// then
		List<CartItemResult> items = cartService.getMyCart(MEMBER_ID).getItems();
		assertThat(items).extracting(CartItemResult::getProductId)
			.containsExactly(soldOutStatus, zeroStock, noStockRow);
		assertThat(items).allSatisfy(item -> assertThat(item)
			.returns(CartItemAvailability.SOLD_OUT, CartItemResult::getAvailability)
			.returns(PRICE, CartItemResult::getPrice)
			.returns(10_000L, CartItemResult::getLineAmount)
			.returns(null, CartItemResult::getStockQuantity));
	}

	@DisplayName("재고가 장바구니 수량보다 많거나 같으면 살 수 있고, 하나라도 적어지면 재고 부족이다")
	@Test
	void getMyCart_whenStockCrossesCartQuantity_changesAvailability() {
		// given
		Long shirt = product("shirt", 6);
		cartItem(MEMBER_ID, shirt, 5, BASE_TIME);

		// when & then
		assertAvailability(CartItemAvailability.AVAILABLE, null);
		decreaseStockService.decrease(shirt, 1);
		assertAvailability(CartItemAvailability.AVAILABLE, null);
		decreaseStockService.decrease(shirt, 1);
		assertAvailability(CartItemAvailability.INSUFFICIENT_STOCK, 4);
	}

	// ── 누구의 무엇이 보이나 ──

	@DisplayName("다른 회원이 담은 상품은 조회에 없다")
	@Test
	void getMyCart_whenOtherMemberHasItems_excludesThem() {
		// given
		Long shirt = product("shirt", 10);
		Long pants = product("pants", 10);
		cartItem(MEMBER_ID, shirt, 2, BASE_TIME);
		cartItem(MEMBER_ID, pants, 1, BASE_TIME);
		cartItem(OTHER_MEMBER_ID, shirt, 7, BASE_TIME);

		// when
		CartResult others = cartService.getMyCart(OTHER_MEMBER_ID);

		// then
		assertThat(others.getItemCount()).isEqualTo(1);
		assertThat(others.getItems()).extracting(CartItemResult::getProductId, CartItemResult::getQuantity)
			.containsExactly(tuple(shirt, 7));
	}

	@DisplayName("상품 행이 없는 장바구니 상품은 목록과 상품 수에서 빠진다")
	@Test
	void getMyCart_whenProductRowMissing_excludesItemFromListAndCount() {
		// given
		Long shirt = product("shirt", 10);
		cartItem(MEMBER_ID, shirt, 1, BASE_TIME);
		cartItem(MEMBER_ID, shirt + 1_000_000, 1, BASE_TIME.plusMinutes(1));

		// when
		CartResult result = cartService.getMyCart(MEMBER_ID);

		// then
		assertThat(result.getItemCount()).isEqualTo(1);
		assertThat(result.getItems()).extracting(CartItemResult::getProductId).containsExactly(shirt);
	}

	// ── 장바구니를 바꾸지 않는 것 ──

	@DisplayName("주문 생성, 상품 수정·삭제, 재고 변경 뒤에도 장바구니의 상품과 수량이 그대로다")
	@Test
	void getMyCart_whenOrderProductAndStockChanged_keepsItemsAndQuantities() {
		// given
		Long memberId = memberPersistence.save(Member.createUser(
			MemberEmail.from("cart-unchanged@example.com"), "password123", MemberUsername.from("ucart"))).getId();
		Long ordered = product("ordered", 10);
		Long updated = product("updated", 10);
		Long deleted = product("deleted", 10);
		Long restocked = product("restocked", 10);
		cartItem(memberId, ordered, 1, BASE_TIME.plusMinutes(3));
		cartItem(memberId, updated, 2, BASE_TIME.plusMinutes(2));
		cartItem(memberId, deleted, 3, BASE_TIME.plusMinutes(1));
		cartItem(memberId, restocked, 4, BASE_TIME);

		// when
		createOrderUseCase.createOrder(OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey("cart-unchanged")
			.items(List.of(OrderCreateItem.builder().productId(ordered).quantity(1).build()))
			.expectedAmount(PRICE)
			.orderSource(OrderSource.CART)
			.build());
		updateProduct(updated, "updated again", 20_000, ProductStatus.STOPPED);
		productService.deleteProduct(deleted);
		decreaseStockService.decrease(restocked, 10);
		increaseStockService.increase(restocked, 1);

		// then
		assertThat(cartService.getMyCart(memberId).getItems())
			.extracting(CartItemResult::getProductId, CartItemResult::getQuantity)
			.containsExactly(tuple(ordered, 1), tuple(updated, 2), tuple(deleted, 3), tuple(restocked, 4));
	}

	// ── 헬퍼 ──

	private CartItemResult onlyItem() {
		CartResult result = cartService.getMyCart(MEMBER_ID);
		assertThat(result.getItems()).hasSize(1);
		return result.getItems().getFirst();
	}

	private void assertAvailability(CartItemAvailability availability, Integer stockQuantity) {
		assertThat(onlyItem())
			.returns(availability, CartItemResult::getAvailability)
			.returns(stockQuantity, CartItemResult::getStockQuantity);
	}

	private CartItem cartItem(Long memberId, Long productId, int quantity, LocalDateTime createdAt) {
		CartItem cartItem = cartPersistence.save(CartItem.create(memberId, productId, quantity));
		cartPersistence.moveCreatedAt(cartItem.getId(), createdAt);
		return cartItem;
	}

	private Long product(String name, int stockQuantity) {
		Long productId = productWithoutStock(name);
		stockPersistence.save(Stock.create(productId, stockQuantity));
		return productId;
	}

	private Long productWithoutStock(String name) {
		return productPersistence.save(Product.create(name, PRICE, null, IMAGE_URL, ProductStatus.ON_SALE)).getId();
	}

	private void updateProduct(Long productId, String name, int price, ProductStatus status) {
		productService.updateProduct(productId, ProductWriteCommand.builder()
			.name(name)
			.price(price)
			.imageUrl(IMAGE_URL)
			.status(status)
			.build());
	}
}
