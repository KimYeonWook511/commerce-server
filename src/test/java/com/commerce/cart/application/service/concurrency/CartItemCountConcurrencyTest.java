package com.commerce.cart.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemCountResult;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 겹친 장바구니 요청의 응답에 실리는 상품 수를 실제 MySQL에서 본다. 먼저 처리된 요청의 결과는 빠지지 않고, 세기 전에
 * 끝난 다른 요청의 결과는 들어간다. 저장소는 실제 메서드를 부르는 spy로 감싸 커밋 직전이나 세기 직전에 세워 두는 데만
 * 쓰고, 상품 수는 실제로 센다.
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
class CartItemCountConcurrencyTest {

	private static final Long MEMBER_ID = 1L;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemsUseCase removeCartItemsUseCase;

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

	// ── 세기 전에 끝난 요청의 결과는 들어간다 ──

	@DisplayName("빈 장바구니에 셔츠 2개를 담고 세기 전에 셔츠 삭제가 끝나면, 담기 응답은 수량 2·상품 수 0이고 삭제 응답은 상품 수 0이다")
	@Test
	void add_whenItemRemovedBeforeCount_answersZeroItems() throws Exception {
		Long shirt = product("shirt");
		PausedRequest<CartItemSummaryResult> adding = pauseBeforeCount(() -> add(shirt, 2));

		CartItemCountResult removed = remove(shirt);
		CartItemSummaryResult added = adding.resume();

		assertThat(added.getQuantity()).isEqualTo(2);
		assertThat(added.getItemCount()).isZero();
		assertThat(removed.getItemCount()).isZero();
		assertThat(cart()).isEmpty();
	}

	@DisplayName("빈 장바구니에서 셔츠 삭제가 세기 전에 셔츠 2개 담기가 끝나면, 두 응답 모두 상품 수 1이다")
	@Test
	void remove_whenItemAddedBeforeCount_answersOneItem() throws Exception {
		Long shirt = product("shirt");
		PausedRequest<CartItemCountResult> removing = pauseBeforeCount(() -> remove(shirt));

		CartItemSummaryResult added = add(shirt, 2);
		CartItemCountResult removed = removing.resume();

		assertThat(added.getItemCount()).isEqualTo(1);
		assertThat(removed.getItemCount()).isEqualTo(1);
		assertThat(cart()).containsOnly(entry(shirt, 2));
	}

	@DisplayName("셔츠와 바지가 담긴 장바구니에서 셔츠의 수량 변경이 세기 전에 셔츠 삭제가 끝나면, 수량 변경의 응답은 상품 수 1이다")
	@Test
	void update_whenItemRemovedBeforeCount_answersOneItem() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");
		put(shirt, 1);
		put(pants, 1);
		PausedRequest<CartItemSummaryResult> changing = pauseBeforeCount(
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, shirt, 3));

		remove(shirt);
		CartItemSummaryResult changed = changing.resume();

		assertThat(changed.getQuantity()).isEqualTo(3);
		assertThat(changed.getItemCount()).isEqualTo(1);
		assertThat(cart()).containsOnly(entry(pants, 1));
	}

	// ── 먼저 처리된 요청의 결과는 빠지지 않는다 ──

	@DisplayName("셔츠 담기가 커밋하지 않은 동안 바지를 담으면, 나중에 커밋한 바지 담기의 응답은 상품 수 2다")
	@Test
	void add_whenEarlierAddCommitsWhileWaiting_countsBoth() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");
		PausedRequest<CartItemSummaryResult> addingShirt = pauseBeforeCommit(() -> add(shirt, 1));
		FutureTask<CartItemSummaryResult> addingPants = new FutureTask<>(() -> add(pants, 1));
		new Thread(addingPants).start();
		await("바지 담기가 셔츠 담기의 커밋을 기다리기 시작한다")
			.atMost(Duration.ofSeconds(WAIT_SECONDS))
			.pollInterval(Duration.ofMillis(50))
			.until(cartPersistence::hasLockWaiter);

		addingShirt.resume();

		assertThat(addingPants.get(WAIT_SECONDS, TimeUnit.SECONDS).getItemCount()).isEqualTo(2);
		assertThat(cart()).containsOnly(entry(shirt, 1), entry(pants, 1));
	}

	@DisplayName("셔츠·바지·블레이저가 담긴 장바구니에서 셔츠 삭제가 커밋하지 않은 동안 바지 삭제가 끝나면, 셔츠 삭제의 응답은 상품 수 1이다")
	@Test
	void remove_whenOtherItemRemovedBeforeCommit_countsBothRemovals() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");
		Long blazer = product("blazer");
		put(shirt, 1);
		put(pants, 1);
		put(blazer, 1);
		PausedRequest<CartItemCountResult> removingShirt = pauseBeforeCommit(() -> remove(shirt));

		remove(pants);
		CartItemCountResult removed = removingShirt.resume();

		assertThat(removed.getItemCount()).isEqualTo(1);
		assertThat(cart()).containsOnly(entry(blazer, 1));
	}

	// ── 순서 만들기 ──

	/** 쓰기를 커밋하고 상품 수를 세기 직전에 세운다 */
	private <T> PausedRequest<T> pauseBeforeCount(Callable<T> request) throws InterruptedException {
		PausedRequest<T> paused = new PausedRequest<>(request);
		willAnswer(invocation -> {
			if (paused.isCurrentThread()) {
				paused.pause();
			}
			return invocation.callRealMethod();
		}).given(cartItemRepository).countByMemberId(any());
		return paused.startAndAwaitPause();
	}

	/** 쓰기 트랜잭션이 할 일을 모두 마치고 커밋하기 직전에 세운다. 그 안에서 상품 수를 셌다면 이미 센 뒤다 */
	private <T> PausedRequest<T> pauseBeforeCommit(Callable<T> request) throws InterruptedException {
		PausedRequest<T> paused = new PausedRequest<>(request);
		Answer<Object> pauseAtCommit = invocation -> {
			Object result = invocation.callRealMethod();
			if (paused.isCurrentThread()) {
				TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
					@Override
					public void beforeCommit(boolean readOnly) {
						paused.pause();
					}
				});
			}
			return result;
		};
		willAnswer(pauseAtCommit).given(cartItemRepository).insertIfNotFull(any());
		willAnswer(pauseAtCommit).given(cartItemRepository).deleteAll(any(), any());
		return paused.startAndAwaitPause();
	}

	private static final class PausedRequest<T> {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final FutureTask<T> task;
		private final Thread thread;

		private PausedRequest(Callable<T> request) {
			this.task = new FutureTask<>(request);
			this.thread = new Thread(task);
		}

		private PausedRequest<T> startAndAwaitPause() throws InterruptedException {
			thread.start();
			assertThat(reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("요청이 세울 곳에 닿지 못했다").isTrue();
			return this;
		}

		private boolean isCurrentThread() {
			return Thread.currentThread() == thread;
		}

		private void pause() {
			reached.countDown();
			try {
				if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
					throw new IllegalStateException("신호를 받기 전에 대기 시간이 지났다");
				}
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}

		private T resume() throws Exception {
			release.countDown();
			return task.get(WAIT_SECONDS, TimeUnit.SECONDS);
		}
	}

	// ── 헬퍼 ──

	private CartItemSummaryResult add(Long productId, int quantity) {
		return addCartItemUseCase.add(
			CartItemAddCommand.builder().memberId(MEMBER_ID).productId(productId).quantity(quantity).build());
	}

	private CartItemCountResult remove(Long productId) {
		return removeCartItemsUseCase.remove(MEMBER_ID, List.of(productId));
	}

	private void put(Long productId, int quantity) {
		cartPersistence.save(CartItem.create(MEMBER_ID, productId, quantity));
	}

	private Long product(String name) {
		Long productId = productPersistence.save(
			Product.create(name, 1000, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, 1000));
		return productId;
	}

	private Map<Long, Integer> cart() {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(MEMBER_ID).stream()
			.collect(Collectors.toMap(CartItem::getProductId, CartItem::getQuantity));
	}
}
