package com.commerce.cart.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willAnswer;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 장바구니 조회는 장바구니 상품·상품·재고를 차례로 읽는다. 장바구니 상품을 읽은 직후 조회를 세워 두고 그 사이 가격과
 * 재고 변경을 커밋시켜, 한 응답의 값이 모두 같은 때의 것인지 본다. 저장소는 실제 메서드를 부르는 spy로 감싸 순서만 잡는다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class
})
class CartServiceConcurrencyTest {

	private static final Long MEMBER_ID = 1L;
	private static final String PAUSED_QUERY = "cart-paused-query";
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private CartService cartService;

	@Autowired
	private ProductService productService;

	@Autowired
	private DecreaseStockService decreaseStockService;

	/** 조회가 장바구니 상품을 읽은 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private CartItemRepository cartItemRepository;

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

	@DisplayName("조회가 장바구니 상품을 읽은 뒤 가격과 재고가 바뀌어도 그 응답은 모두 바뀌기 전 값이고, 다음 조회에 바뀐 값이 보인다")
	@Test
	void getMyCart_whenPriceAndStockChangeAfterItemsRead_returnsValuesBeforeChange() throws InterruptedException {
		// given
		Long productId = productPersistence.save(
			Product.create("before", 10_000, null, "https://example.com/before.png", ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, 5));
		cartPersistence.save(CartItem.create(MEMBER_ID, productId, 5));

		// when
		CartResult result = getMyCartWhilePaused(() -> {
			productService.updateProduct(productId, ProductWriteCommand.builder()
				.name("after")
				.price(20_000)
				.imageUrl("https://example.com/after.png")
				.status(ProductStatus.ON_SALE)
				.build());
			decreaseStockService.decrease(productId, 2);
		});

		// then
		assertThat(result.getItems()).singleElement().usingRecursiveComparison().isEqualTo(CartItemResult.builder()
			.productId(productId)
			.name("before")
			.imageUrl("https://example.com/before.png")
			.price(10_000)
			.quantity(5)
			.lineAmount(50_000L)
			.availability(CartItemAvailability.AVAILABLE)
			.build());
		assertThat(cartService.getMyCart(MEMBER_ID).getItems()).singleElement().usingRecursiveComparison()
			.isEqualTo(CartItemResult.builder()
				.productId(productId)
				.name("after")
				.imageUrl("https://example.com/after.png")
				.price(20_000)
				.quantity(5)
				.lineAmount(100_000L)
				.availability(CartItemAvailability.INSUFFICIENT_STOCK)
				.stockQuantity(3)
				.build());
	}

	/** 조회를 장바구니 상품을 읽은 직후 세워 두고, 변경이 커밋된 뒤 이어 간다 */
	private CartResult getMyCartWhilePaused(Runnable change) throws InterruptedException {
		CountDownLatch itemsRead = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		willAnswer(invocation -> {
			Object cartItems = invocation.callRealMethod();
			if (PAUSED_QUERY.equals(Thread.currentThread().getName())) {
				itemsRead.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return cartItems;
		}).given(cartItemRepository).findAllByMemberIdOrderByCreatedAtDescIdDesc(MEMBER_ID);

		AtomicReference<CartResult> result = new AtomicReference<>();
		AtomicReference<Throwable> error = new AtomicReference<>();
		Thread query = new Thread(() -> {
			try {
				result.set(cartService.getMyCart(MEMBER_ID));
			} catch (Throwable ex) {
				error.set(ex);
			}
		}, PAUSED_QUERY);
		query.start();

		assertThat(itemsRead.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("조회가 장바구니 상품을 읽지 못했다").isTrue();
		try {
			change.run();
		} finally {
			resume.countDown();
		}
		query.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		assertThat(query.isAlive()).as("조회가 끝나지 않았다").isFalse();
		assertThat(resumedBySignal).as("조회가 신호를 받기 전에 대기 시간이 지났다").isTrue();
		assertThat(error.get()).isNull();
		return result.get();
	}
}
