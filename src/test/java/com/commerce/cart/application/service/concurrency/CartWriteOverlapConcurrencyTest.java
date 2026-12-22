package com.commerce.cart.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 순서에 따라 답이 갈리는 겹친 장바구니 요청의 순서를 정해 두고 실제 MySQL에서 본다. 앞선 쪽을 커밋하지 않은 채 세워
 * 두고, 뒤쪽이 잠금을 기다리기 시작한 것을 MySQL의 잠금 대기 정보로 확인한 뒤 앞선 쪽을 잇는다. 저장소는 실제 메서드를
 * 부르는 spy로 감싸 세워 두는 것과 부른 횟수를 세는 데만 쓴다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class
})
class CartWriteOverlapConcurrencyTest {

	private static final Long MEMBER_ID = 1L;
	private static final String EARLIER = "cart-earlier-request";
	private static final String LATER = "cart-later-request";
	private static final long WAIT_SECONDS = 10;
	/** 데드락에서 MySQL은 고친 행이 적은 쪽을 롤백한다. 장바구니 요청이 지도록 상대가 이만큼 고쳐 둔다 */
	private static final int ROWS_CHANGED_BY_OPPONENT = 30;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemsUseCase removeCartItemsUseCase;

	@MockitoSpyBean
	private CartItemRepository cartItemRepository;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private DataSource dataSource;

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

	// ── 앞 담기의 커밋을 기다린다 ──

	@DisplayName("19개에서 앞 담기가 커밋하지 않은 동안 다른 새 상품을 담으면, 앞 담기의 커밋을 기다린 뒤 CART_FULL을 받는다")
	@Test
	void add_whenEarlierAddTakesLastSlot_waitsAndIsRejected() throws Exception {
		fill(19);
		Long shirt = product("shirt");
		Long pants = product("pants");

		Overlap overlap = overlapAdds(() -> add(shirt, 1), () -> add(pants, 1), false);

		assertAnswered(overlap.earlier(), 1);
		assertRejected(overlap.later(), CartErrorCode.CART_FULL);
		assertThat(cart()).hasSize(20).containsKey(shirt).doesNotContainKey(pants);
	}

	@DisplayName("19개에서 앞 담기가 롤백되면 기다리던 다른 새 상품이 담긴다")
	@Test
	void add_whenEarlierAddRollsBack_takesLastSlot() throws Exception {
		fill(19);
		Long shirt = product("shirt");
		Long pants = product("pants");

		Overlap overlap = overlapAdds(() -> add(shirt, 1), () -> add(pants, 1), true);

		assertThat(overlap.earlier().error()).isInstanceOf(EarlierAddFailure.class);
		assertAnswered(overlap.later(), 1);
		assertThat(cart()).hasSize(20).containsKey(pants).doesNotContainKey(shirt);
	}

	@DisplayName("19개에서 같은 새 상품의 앞 담기가 커밋하지 않은 동안 담으면, 가득 찼다는 거부 대신 앞 담기의 수량에 더해진다")
	@Test
	void add_whenEarlierAddsSameProductToLastSlot_addsQuantity() throws Exception {
		fill(19);
		Long shirt = product("shirt");

		Overlap overlap = overlapAdds(() -> add(shirt, 2), () -> add(shirt, 3), false);

		assertAnswered(overlap.earlier(), 2);
		assertAnswered(overlap.later(), 5);
		assertThat(cart()).hasSize(20).contains(entry(shirt, 5));
	}

	@DisplayName("19개에서 같은 새 상품 50개와 60개가 겹치면 늦은 쪽이 CART_QUANTITY_OUT_OF_RANGE를 받는다")
	@Test
	void add_whenEarlierAddsSameProductAndSumExceedsMax_isRejected() throws Exception {
		fill(19);
		Long shirt = product("shirt");

		Overlap overlap = overlapAdds(() -> add(shirt, 50), () -> add(shirt, 60), false);

		assertAnswered(overlap.earlier(), 50);
		assertRejected(overlap.later(), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart()).hasSize(20).contains(entry(shirt, 50));
	}

	// ── 읽은 뒤 빠진 상품 ──

	@DisplayName("담으려는 상품이 읽은 뒤 삭제로 장바구니에서 빠지면, 삭제는 성공하고 담기는 새 상품으로 다시 처리되어 넣은 수량만큼 담긴다")
	@Test
	void add_whenItemRemovedAfterRead_retriesAsNewItem() throws Exception {
		Long shirt = product("shirt");
		put(shirt, 2);
		CountDownLatch read = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		willAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (Thread.currentThread().getName().equals(EARLIER) && read.getCount() > 0) {
				read.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		}).given(cartItemRepository).findByMemberIdAndProductId(any(), any());

		RequestThread request = RequestThread.start(EARLIER, () -> add(shirt, 3));
		assertThat(read.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("담기가 상품을 읽지 못했다").isTrue();
		int countAfterRemove = removeCartItemsUseCase.remove(MEMBER_ID, List.of(shirt)).getItemCount();
		resume.countDown();
		request.join();

		assertThat(resumedBySignal).as("담기가 신호를 받기 전에 대기 시간이 지났다").isTrue();
		assertThat(countAfterRemove).isZero();
		assertAnswered(request, 3);
		assertThat(cart()).containsOnly(entry(shirt, 3));
	}

	// ── 잠그는 순서 ──

	/** 다른 행이 더 있으면 힌트가 없어도 인덱스를 써서 순서가 맞으므로, 테이블에 이 20개만 둔다 */
	@DisplayName("상품 번호가 큰 것부터 담긴 20개를 모두 지우는 요청은 번호가 가장 작은 상품을 기다리는 동안 나머지 19개를 잠그지 않는다")
	@Test
	void remove_whenSmallestProductLocked_waitsWithoutLockingOthers() throws Exception {
		List<Long> productIds = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			productIds.add(product("item-" + i));
		}
		productIds.reversed().forEach(productId -> put(productId, 1));
		Long smallest = productIds.getFirst();
		AtomicReference<RequestThread> request = new AtomicReference<>();

		List<Long> lockedWhileWaiting = transactionTemplate.execute(status -> {
			lockByProduct(smallest).run();
			request.set(RequestThread.start(LATER,
				() -> removeCartItemsUseCase.remove(MEMBER_ID, productIds).getItemCount()));
			awaitLockWaiter();
			return cartPersistence.findLockedProductIds(MEMBER_ID, productIds);
		});
		request.get().join();

		assertThat(lockedWhileWaiting).containsExactly(smallest);
		assertAnswered(request.get(), 0);
		assertThat(cart()).isEmpty();
	}

	// ── 데드락 ──

	@DisplayName("있는 상품의 담기가 데드락으로 롤백되면 다시 처리되어 수량이 한 번만 더해진다")
	@Test
	void add_whenExistingItemDeadlocked_retriesAndAddsOnce() throws Exception {
		Long shirt = product("shirt");
		CartItem item = put(shirt, 2);

		RequestThread request = loseToDeadlock(lockById(item), lockByProduct(shirt), () -> add(shirt, 3));

		assertAnswered(request, 5);
		assertThat(cart()).containsOnly(entry(shirt, 5));
		then(cartItemRepository).should(times(2)).addQuantity(any(), any(), anyInt());
	}

	@DisplayName("새 상품의 담기가 데드락으로 롤백되면 다시 처리되어 담긴다")
	@Test
	void add_whenNewItemDeadlocked_retriesAndInserts() throws Exception {
		Long smaller = product("smaller");
		Long larger = product("larger");
		Long shirt = product("shirt");
		put(smaller, 1);
		put(larger, 1);

		RequestThread request = loseToDeadlock(lockByProduct(larger), lockByProduct(smaller), () -> add(shirt, 3));

		assertAnswered(request, 3);
		assertThat(cart()).containsOnly(entry(smaller, 1), entry(larger, 1), entry(shirt, 3));
		then(cartItemRepository).should(times(2)).insertIfNotFull(any());
	}

	@DisplayName("수량 변경이 데드락으로 롤백되면 다시 처리되어 바뀐다")
	@Test
	void update_whenDeadlocked_retriesAndChanges() throws Exception {
		Long shirt = product("shirt");
		CartItem item = put(shirt, 2);

		RequestThread request = loseToDeadlock(lockById(item), lockByProduct(shirt),
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, shirt, 7).getQuantity());

		assertAnswered(request, 7);
		assertThat(cart()).containsOnly(entry(shirt, 7));
		then(cartItemRepository).should(times(2)).changeQuantity(any(), any(), anyInt());
	}

	@DisplayName("삭제가 데드락으로 롤백되면 다시 처리되어 지워진다")
	@Test
	void remove_whenDeadlocked_retriesAndRemoves() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");
		CartItem item = put(shirt, 2);
		put(pants, 1);

		RequestThread request = loseToDeadlock(lockById(item), lockByProduct(shirt),
			() -> removeCartItemsUseCase.remove(MEMBER_ID, List.of(shirt)).getItemCount());

		assertAnswered(request, 1);
		assertThat(cart()).containsOnly(entry(pants, 1));
		then(cartItemRepository).should(times(2)).deleteAll(any(), any());
	}

	// ── 락 대기 시간 초과 ──

	@DisplayName("담기·수량 변경·삭제가 락을 기다리다 시간이 지나면 다시 하지 않고 INTERNAL_ERROR를 받으며 장바구니는 그대로다")
	@Test
	void write_whenLockWaitTimesOut_returnsInternalErrorWithoutRetry() throws Exception {
		Long shirt = product("shirt");
		CartItem item = put(shirt, 2);
		willReturn(new AuthenticationContext(MEMBER_ID, Role.ROLE_USER)).given(tokenValidator).validate("access-token");
		willAnswer(withShortLockWait()).given(cartItemRepository).addQuantity(any(), any(), anyInt());
		willAnswer(withShortLockWait()).given(cartItemRepository).changeQuantity(any(), any(), anyInt());
		willAnswer(withShortLockWait()).given(cartItemRepository).deleteAll(any(), any());

		try (Connection opponent = dataSource.getConnection()) {
			opponent.setAutoCommit(false);
			try (PreparedStatement lock = opponent.prepareStatement(
				"SELECT id FROM tbl_cart_item WHERE id = ? FOR UPDATE")) {
				lock.setLong(1, item.getId());
				lock.executeQuery();

				assertInternalError(post("/cart/items").contentType(MediaType.APPLICATION_JSON)
					.content("{\"productId\": %d, \"quantity\": 1}".formatted(shirt)));
				assertInternalError(patch("/cart/items/" + shirt).contentType(MediaType.APPLICATION_JSON)
					.content("{\"quantity\": 9}"));
				assertInternalError(delete("/cart/items").param("productIds", shirt.toString()));
			} finally {
				opponent.rollback();
				opponent.setAutoCommit(true);
			}
		}

		assertThat(cart()).containsOnly(entry(shirt, 2));
		then(cartItemRepository).should(times(1)).addQuantity(any(), any(), anyInt());
		then(cartItemRepository).should(times(1)).changeQuantity(any(), any(), anyInt());
		then(cartItemRepository).should(times(1)).deleteAll(any(), any());
	}

	private void assertInternalError(MockHttpServletRequestBuilder request) throws Exception {
		mockMvc.perform(request.header("Authorization", "Bearer access-token"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
	}

	/** 이 트랜잭션의 연결만 락을 1초 기다리게 하고 실제 메서드를 부른다 */
	private Answer<Object> withShortLockWait() {
		return invocation -> {
			jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = 1");
			try {
				return invocation.callRealMethod();
			} finally {
				jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = DEFAULT");
			}
		};
	}

	// ── 순서 만들기 ──

	/** 앞 담기를 새 상품을 넣은 직후 커밋하지 않은 채 세워 두고 뒤 담기를 보낸다 */
	private Overlap overlapAdds(Supplier<Integer> earlier, Supplier<Integer> later, boolean earlierRollsBack)
		throws Exception {
		CountDownLatch inserted = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		willAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (Thread.currentThread().getName().equals(EARLIER)) {
				inserted.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
				if (earlierRollsBack) {
					throw new EarlierAddFailure();
				}
			}
			return result;
		}).given(cartItemRepository).insertIfNotFull(any());

		RequestThread earlierRequest = RequestThread.start(EARLIER, earlier);
		assertThat(inserted.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("앞 담기가 상품을 넣지 못했다").isTrue();
		RequestThread laterRequest = RequestThread.start(LATER, later);
		awaitLockWaiter();
		resume.countDown();

		earlierRequest.join();
		laterRequest.join();
		assertThat(resumedBySignal).as("앞 담기가 신호를 받기 전에 대기 시간이 지났다").isTrue();
		return new Overlap(earlierRequest, laterRequest);
	}

	/**
	 * 상대 트랜잭션이 다른 테이블의 행을 여럿 고치고 첫 잠금을 쥔 채 장바구니 요청을 보낸다. 장바구니 요청이 그 잠금을
	 * 기다리기 시작하면, 상대가 장바구니 요청이 쥔 행을 잠가 데드락을 만든다. 고친 행이 적은 장바구니 요청이 롤백된다.
	 */
	private RequestThread loseToDeadlock(Runnable firstLock, Runnable secondLock, Supplier<Integer> request)
		throws Exception {
		for (int i = 0; i < ROWS_CHANGED_BY_OPPONENT; i++) {
			productPersistence.save(Product.create("changed-" + i, 1000, null, null, ProductStatus.STOPPED));
		}
		AtomicReference<RequestThread> started = new AtomicReference<>();
		transactionTemplate.executeWithoutResult(status -> {
			assertThat(jdbcTemplate.update("UPDATE tbl_product SET price = price + 1 WHERE status = 'STOPPED'"))
				.isEqualTo(ROWS_CHANGED_BY_OPPONENT);
			firstLock.run();
			started.set(RequestThread.start(LATER, request));
			awaitLockWaiter();
			secondLock.run();
		});
		started.get().join();
		return started.get();
	}

	private Runnable lockById(CartItem item) {
		return () -> jdbcTemplate.queryForObject(
			"SELECT id FROM tbl_cart_item WHERE id = ? FOR UPDATE", Long.class, item.getId());
	}

	private Runnable lockByProduct(Long productId) {
		return () -> jdbcTemplate.queryForObject(
			"SELECT id FROM tbl_cart_item WHERE member_id = ? AND product_id = ? FOR UPDATE", Long.class,
			MEMBER_ID, productId);
	}

	private void awaitLockWaiter() {
		await("장바구니 요청이 잠금을 기다리기 시작한다")
			.atMost(Duration.ofSeconds(WAIT_SECONDS))
			.pollInterval(Duration.ofMillis(50))
			.until(cartPersistence::hasLockWaiter);
	}

	private record Overlap(RequestThread earlier, RequestThread later) {
	}

	/** 앞 담기를 넣은 뒤 롤백시키려고 던진다 */
	private static final class EarlierAddFailure extends RuntimeException {
	}

	private static final class RequestThread {

		private final Thread thread;
		private final AtomicReference<Integer> result = new AtomicReference<>();
		private final AtomicReference<Throwable> error = new AtomicReference<>();

		private RequestThread(String name, Supplier<Integer> request) {
			this.thread = new Thread(() -> {
				try {
					result.set(request.get());
				} catch (Throwable ex) {
					error.set(ex);
				}
			}, name);
		}

		static RequestThread start(String name, Supplier<Integer> request) {
			RequestThread requestThread = new RequestThread(name, request);
			requestThread.thread.start();
			return requestThread;
		}

		Integer result() {
			return result.get();
		}

		Throwable error() {
			return error.get();
		}

		void join() throws InterruptedException {
			thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
			assertThat(thread.isAlive()).as(thread.getName() + "이 끝나지 않았다").isFalse();
		}
	}

	// ── 헬퍼 ──

	private static void assertAnswered(RequestThread request, int expected) {
		assertThat(request.error()).isNull();
		assertThat(request.result()).isEqualTo(expected);
	}

	private static void assertRejected(RequestThread request, CartErrorCode expected) {
		assertThat(request.error()).isInstanceOfSatisfying(CartException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	private int add(Long productId, int quantity) {
		CartItemSummaryResult result = addCartItemUseCase.add(
			CartItemAddCommand.builder().memberId(MEMBER_ID).productId(productId).quantity(quantity).build());
		return result.getQuantity();
	}

	private void fill(int count) {
		for (int i = 0; i < count; i++) {
			put(product("filler-" + i), 1);
		}
	}

	private CartItem put(Long productId, int quantity) {
		return cartPersistence.save(CartItem.create(MEMBER_ID, productId, quantity));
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
