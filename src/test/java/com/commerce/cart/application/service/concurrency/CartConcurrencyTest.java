package com.commerce.cart.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartRules;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 장바구니 요청을 함께 시작해, 누가 먼저 처리되든 하나씩 차례로 처리한 결과 가운데 하나인지 실제 MySQL에서 본다 */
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
class CartConcurrencyTest {

	private static final Long MEMBER_ID = 1L;
	private static final long WAIT_SECONDS = 20;

	@Autowired
	private AddCartItemUseCase addCartItemUseCase;

	@Autowired
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@Autowired
	private RemoveCartItemsUseCase removeCartItemsUseCase;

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

	// ── 이미 있는 상품 ──

	@DisplayName("이미 있는 상품을 동시에 담으면 한도 안에서는 모두 성공하고 수량이 모두 더해진다")
	@Test
	void add_whenExistingItemWithinLimit_allSucceedAndSum() throws Exception {
		Long shirt = product("shirt");
		put(shirt, 10);

		List<Throwable> errors = runTogether(
			() -> add(MEMBER_ID, shirt, 1), () -> add(MEMBER_ID, shirt, 2), () -> add(MEMBER_ID, shirt, 3));

		assertThat(errors).isEmpty();
		assertThat(cart(MEMBER_ID)).containsOnly(entry(shirt, 16));
	}

	@DisplayName("97개에 1개씩 세 번 동시에 담으면 둘만 담기고 하나는 CART_QUANTITY_OUT_OF_RANGE를 받아 99개가 된다")
	@Test
	void add_whenExistingItemCrossesLimit_onlyFittingOnesSucceed() throws Exception {
		Long shirt = product("shirt");
		put(shirt, 97);

		List<Throwable> errors = runTogether(
			() -> add(MEMBER_ID, shirt, 1), () -> add(MEMBER_ID, shirt, 1), () -> add(MEMBER_ID, shirt, 1));

		assertSingleRejection(errors, CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).containsOnly(entry(shirt, 99));
	}

	@DisplayName("같은 상품의 수량을 동시에 바꾸면 모두 성공하고 그 가운데 하나의 수량이 남는다")
	@Test
	void update_whenConcurrent_allSucceedAndOneRemains() throws Exception {
		Long shirt = product("shirt");
		put(shirt, 5);

		List<Throwable> errors = runTogether(
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, shirt, 7),
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, shirt, 8),
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, shirt, 9));

		assertThat(errors).isEmpty();
		assertThat(cart(MEMBER_ID)).containsOnlyKeys(shirt);
		assertThat(cart(MEMBER_ID).get(shirt)).isIn(7, 8, 9);
	}

	// ── 장바구니에 없던 상품 ──

	@DisplayName("장바구니에 없는 같은 상품 2개와 3개를 동시에 담으면 둘 다 성공하고 5개 한 줄이 된다")
	@RepeatedTest(5)
	void add_whenSameNewItem_bothSucceedOnOneRow() throws Exception {
		Long shirt = product("shirt");

		List<Throwable> errors = runTogether(() -> add(MEMBER_ID, shirt, 2), () -> add(MEMBER_ID, shirt, 3));

		assertThat(errors).isEmpty();
		assertThat(cart(MEMBER_ID)).containsOnly(entry(shirt, 5));
	}

	@DisplayName("장바구니에 없는 같은 상품 50개와 60개를 동시에 담으면 하나만 담기고 다른 하나는 CART_QUANTITY_OUT_OF_RANGE다")
	@RepeatedTest(5)
	void add_whenSameNewItemExceedsLimitTogether_onlyOneSucceeds() throws Exception {
		Long shirt = product("shirt");

		List<Throwable> errors = runTogether(() -> add(MEMBER_ID, shirt, 50), () -> add(MEMBER_ID, shirt, 60));

		assertSingleRejection(errors, CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		assertThat(cart(MEMBER_ID)).containsOnlyKeys(shirt);
		assertThat(cart(MEMBER_ID).get(shirt)).isIn(50, 60);
	}

	@DisplayName("상품이 19개일 때 새 상품 둘을 동시에 담으면 하나만 담기고 다른 하나는 CART_FULL이며 상품 수는 20이다")
	@RepeatedTest(5)
	void add_whenTwoNewItemsForLastSlot_onlyOneSucceeds() throws Exception {
		for (int i = 0; i < 19; i++) {
			put(product("filler-" + i), 1);
		}
		Long shirt = product("shirt");
		Long pants = product("pants");

		List<Throwable> errors = runTogether(() -> add(MEMBER_ID, shirt, 1), () -> add(MEMBER_ID, pants, 1));

		assertSingleRejection(errors, CartErrorCode.CART_FULL);
		assertThat(cart(MEMBER_ID)).hasSize(20);
	}

	@DisplayName("담은 적 없는 회원이 서로 다른 상품 둘을 동시에 처음 담아도 둘 다 담긴다")
	@RepeatedTest(5)
	void add_whenNewMemberAddsTwoItems_bothSucceed() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");

		List<Throwable> errors = runTogether(() -> add(MEMBER_ID, shirt, 1), () -> add(MEMBER_ID, pants, 2));

		assertThat(errors).isEmpty();
		assertThat(cart(MEMBER_ID)).containsOnly(entry(shirt, 1), entry(pants, 2));
	}

	/** 빈 장바구니의 첫 담기는 같은 빈 구간을 잠가 데드락이 잦고, 드물게 다시 해도 끝까지 진다. 진 담기는 아무것도 남기지 않는다 */
	@DisplayName("담은 적 없는 회원 10명이 동시에 처음 담으면 적어도 5명은 담기고, 나머지는 경합에 모두 져 장바구니가 비어 있다")
	@RepeatedTest(20)
	void add_whenTenNewMembersAddFirstItem_succeedsOrLeavesCartEmpty() throws Exception {
		Long shirt = product("shirt");

		List<Optional<Throwable>> outcomes = runEachTogether(IntStream.rangeClosed(1, 10)
			.mapToObj(member -> (Runnable)() -> add((long)member, shirt, member))
			.toArray(Runnable[]::new));

		assertThat(outcomes).filteredOn(Optional::isEmpty).hasSizeGreaterThanOrEqualTo(5);
		for (int member = 1; member <= 10; member++) {
			Optional<Throwable> error = outcomes.get(member - 1);
			if (error.isEmpty()) {
				assertThat(cart((long)member)).containsOnly(entry(shirt, member));
			} else {
				assertSingleRejection(List.of(error.get()), CartErrorCode.CART_CONTENTION_EXHAUSTED);
				assertThat(cart((long)member)).isEmpty();
			}
		}
	}

	// ── 담기·수량 변경·삭제를 섞는다 ──
	// 지운 상품을 다시 담는 것도 새 상품 담기다. 없는 번호의 삭제와 새 상품 담기 셋 이상이 겹치면 삭제도 드물게 끝까지
	// 져서, 담기는 한 번에 둘까지만 보낸다.

	@DisplayName("두 상품의 담기·수량 변경·삭제를 섞어 동시에 보내면 최종 장바구니와 각 응답이 어떤 한 순서로 처리한 결과와 같다")
	@RepeatedTest(10)
	void mixed_whenSameItemsChanged_endsAsSomeSerialOrder() throws Exception {
		Long shirt = product("shirt");
		Long absent = product("absent");
		Long pants = product("pants");
		put(shirt, 5);
		put(pants, 95);

		assertEndsAsSomeSerialOrder(
			adding(shirt, 3), adding(pants, 5), changing(shirt, 4), changing(pants, 1),
			removing(List.of(shirt)), removing(List.of(pants, absent)));
	}

	@DisplayName("상품이 19개일 때 새 상품 담기 둘과 수량 변경·삭제를 섞어 동시에 보내도 어떤 한 순서로 처리한 결과와 같다")
	@RepeatedTest(10)
	void mixed_whenCartNearlyFull_endsAsSomeSerialOrder() throws Exception {
		List<Long> fillers = new ArrayList<>();
		for (int i = 0; i < 19; i++) {
			fillers.add(product("filler-" + i));
			put(fillers.getLast(), 1);
		}
		Long absent = product("absent");
		Long shirt = product("shirt");
		Long pants = product("pants");

		assertEndsAsSomeSerialOrder(
			adding(shirt, 2), adding(pants, 3), changing(fillers.get(0), 7), changing(shirt, 9),
			removing(List.of(absent, fillers.get(0))));
	}

	@DisplayName("상품 번호 순서를 서로 거꾸로 넣은 삭제 둘을 담기·수량 변경과 섞어 동시에 보내도 어떤 한 순서로 처리한 결과와 같다")
	@RepeatedTest(10)
	void mixed_whenRemovalsListItemsInReverse_endsAsSomeSerialOrder() throws Exception {
		Long shirt = product("shirt");
		Long pants = product("pants");
		Long absent = product("absent");
		Long blazer = product("blazer");
		Long socks = product("socks");
		put(blazer, 1);
		put(pants, 2);
		put(shirt, 3);

		assertEndsAsSomeSerialOrder(
			removing(List.of(shirt, pants, blazer)), removing(List.of(blazer, absent, pants, shirt)),
			changing(pants, 7), adding(shirt, 2), adding(socks, 1));
	}

	/**
	 * 담기가 경합에 모두 져서 받은 서버 오류만 허용하고, 그 담기는 없던 것으로 본다. 다른 원인의 서버 오류도 응답 코드가
	 * 같으므로 예외의 오류 코드로 가른다.
	 */
	private void assertEndsAsSomeSerialOrder(CartRequest... requests) throws Exception {
		Map<Long, Integer> before = cart(MEMBER_ID);
		Map<CartRequest, Answer> answers = new ConcurrentHashMap<>();

		List<Throwable> errors = runTogether(List.of(requests).stream()
			.map(request -> (Runnable)() -> answers.put(request, answerOf(request)))
			.toArray(Runnable[]::new));

		assertThat(errors).isEmpty();
		List<CartRequest> processed = new ArrayList<>();
		for (CartRequest request : requests) {
			if (answers.get(request).rejection() == CartErrorCode.CART_CONTENTION_EXHAUSTED) {
				assertThat(request.isAdd()).as("%s가 경합에 모두 졌다", request).isTrue();
			} else {
				processed.add(request);
			}
		}
		Map<Long, Integer> after = cart(MEMBER_ID);
		assertThat(isSomeSerialOrder(before, processed, answers, after))
			.as("어떤 순서로도 나올 수 없는 결과다. 처음 %s, 응답 %s, 끝 %s", before, answers, after)
			.isTrue();
	}

	private static Answer answerOf(CartRequest request) {
		try {
			return Answer.accepted(request.send().get());
		} catch (CartException ex) {
			return Answer.rejected((CartErrorCode)ex.getErrorCode());
		}
	}

	/** 남은 요청을 하나씩 먼저 처리해 보며, 응답이 모두 같고 끝난 장바구니도 같은 순서가 있는지 찾는다 */
	private static boolean isSomeSerialOrder(Map<Long, Integer> cart, List<CartRequest> remaining,
		Map<CartRequest, Answer> answers, Map<Long, Integer> after) {
		if (remaining.isEmpty()) {
			return cart.equals(after);
		}
		for (CartRequest next : remaining) {
			Map<Long, Integer> changed = new HashMap<>(cart);
			if (!next.process().apply(changed).equals(answers.get(next))) {
				continue;
			}
			List<CartRequest> rest = remaining.stream().filter(request -> request != next).toList();
			if (isSomeSerialOrder(changed, rest, answers, after)) {
				return true;
			}
		}
		return false;
	}

	private CartRequest adding(Long productId, int quantity) {
		return new CartRequest("담기 %d번 %d개".formatted(productId, quantity), true,
			() -> addCartItemUseCase.add(CartItemAddCommand.builder()
				.memberId(MEMBER_ID).productId(productId).quantity(quantity).build()).getQuantity(),
			cart -> {
				int added = cart.getOrDefault(productId, 0) + quantity;
				if (added > CartRules.MAX_QUANTITY) {
					return Answer.rejected(CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
				}
				if (!cart.containsKey(productId) && cart.size() >= CartRules.MAX_ITEMS) {
					return Answer.rejected(CartErrorCode.CART_FULL);
				}
				cart.put(productId, added);
				return Answer.accepted(added);
			});
	}

	private CartRequest changing(Long productId, int quantity) {
		return new CartRequest("수량 변경 %d번 %d개".formatted(productId, quantity), false,
			() -> updateCartItemQuantityUseCase.update(MEMBER_ID, productId, quantity).getQuantity(),
			cart -> cart.replace(productId, quantity) == null
				? Answer.rejected(CartErrorCode.CART_ITEM_NOT_FOUND) : Answer.accepted(quantity));
	}

	private CartRequest removing(List<Long> productIds) {
		return new CartRequest("삭제 %s번".formatted(productIds), false,
			() -> {
				removeCartItemsUseCase.remove(MEMBER_ID, productIds);
				return null;
			},
			cart -> {
				productIds.forEach(cart::remove);
				return Answer.accepted(null);
			});
	}

	/**
	 * @param send    실제로 보내고 응답의 수량을 돌려준다. 삭제는 null
	 * @param process 이 장바구니에서 이 요청 하나를 처리했을 때의 응답. 장바구니도 바꾼다
	 */
	private record CartRequest(String name, boolean isAdd, Supplier<Integer> send,
		Function<Map<Long, Integer>, Answer> process) {

		@Override
		public String toString() {
			return name;
		}
	}

	private record Answer(Integer quantity, CartErrorCode rejection) {

		static Answer accepted(Integer quantity) {
			return new Answer(quantity, null);
		}

		static Answer rejected(CartErrorCode rejection) {
			return new Answer(null, rejection);
		}
	}

	// ── 헬퍼 ──

	/** 모두 한꺼번에 시작해 끝날 때까지 기다리고, 실패한 것의 예외만 돌려준다 */
	private static List<Throwable> runTogether(Runnable... requests) throws Exception {
		return runEachTogether(requests).stream().flatMap(Optional::stream).toList();
	}

	/** 모두 한꺼번에 시작해 끝날 때까지 기다리고, 넘긴 순서대로 예외를 돌려준다. 성공한 것은 비어 있다 */
	private static List<Optional<Throwable>> runEachTogether(Runnable... requests) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService executor = Executors.newFixedThreadPool(requests.length)) {
			List<Future<Throwable>> futures = new ArrayList<>();
			for (Runnable request : requests) {
				futures.add(executor.submit(() -> {
					start.await();
					try {
						request.run();
						return null;
					} catch (Throwable ex) {
						return ex;
					}
				}));
			}
			start.countDown();

			List<Optional<Throwable>> outcomes = new ArrayList<>();
			for (Future<Throwable> future : futures) {
				outcomes.add(Optional.ofNullable(future.get(WAIT_SECONDS, TimeUnit.SECONDS)));
			}
			return outcomes;
		}
	}

	private static void assertSingleRejection(List<Throwable> errors, CartErrorCode expected) {
		assertThat(errors).singleElement().isInstanceOfSatisfying(CartException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	private void add(Long memberId, Long productId, int quantity) {
		addCartItemUseCase.add(
			CartItemAddCommand.builder().memberId(memberId).productId(productId).quantity(quantity).build());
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

	private Map<Long, Integer> cart(Long memberId) {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(memberId).stream()
			.collect(Collectors.toMap(CartItem::getProductId, CartItem::getQuantity));
	}
}
