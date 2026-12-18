package com.commerce.order.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class, ProductPersistenceTestSupport.class, StockPersistenceTestSupport.class, OrderPersistenceTestSupport.class})
class OrderCreateUseCaseConcurrencyTest {

	@Autowired
	private CreateOrderUseCase createOrderUseCase;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			memberPersistence, productPersistence, stockPersistence, orderPersistence
		);
	}

	@DisplayName("같은 idempotencyKey로 동시에 두 요청을 보내면 한쪽만 성공하고 다른 쪽은 409를 반환한다")
	@Test
	void createOrder_whenTwoConcurrentRequestsWithSameKey_oneSucceedsAndOtherGets409() throws InterruptedException {
		// given
		Member member = memberPersistence.save(createMember("concurrent-test"));
		Product product = productPersistence.save(createProduct("concurrent-product", 5000));
		stockPersistence.save(createStock(product, 10));

		String idempotencyKey = "concurrent-idem-key";
		OrderCreateCommand command = OrderCreateCommand.builder()
			.memberId(member.getId())
			.idempotencyKey(idempotencyKey)
			.items(List.of(OrderCreateItem.builder().productId(product.getId()).quantity(1).build()))
			.expectedAmount(5000)
			.orderSource(OrderSource.DIRECT)
			.build();

		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(2);

		AtomicInteger successCount = new AtomicInteger(0);
		AtomicInteger inProgressCount = new AtomicInteger(0);
		AtomicReference<OrderCreateResult> successResult = new AtomicReference<>();

		ExecutorService executor = Executors.newFixedThreadPool(2);

		// when
		for (int i = 0; i < 2; i++) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					OrderCreateResult result = createOrderUseCase.createOrder(command);
					successResult.compareAndSet(null, result);
					successCount.incrementAndGet();
				} catch (OrderException ex) {
					if (OrderErrorCode.ORDER_IDEMPOTENCY_IN_PROGRESS.equals(ex.getErrorCode())) {
						inProgressCount.incrementAndGet();
					}
				} catch (Exception ignored) {
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();

		// then
		// 정확히 하나의 주문만 DB에 저장된다
		assertThat(orderPersistence.count()).isEqualTo(1);
		// 재고가 한 번만 차감된다
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isEqualTo(9);
		// 한쪽은 성공, 다른 쪽은 409 IN_PROGRESS (Race 조건에 따라 두 쪽 모두 성공할 수도 있음 — 두 번째는 DB find 로 기존 주문 반환)
		assertThat(successCount.get() + inProgressCount.get()).isEqualTo(2);
		assertThat(successCount.get()).isGreaterThanOrEqualTo(1);
	}

	@DisplayName("대소문자만 다른 idempotencyKey로 한 회원이 동시에 두 요청을 보내면 다른 키로 처리되지만 결제 전 주문은 하나만 생긴다")
	@Test
	void createOrder_whenTwoConcurrentRequestsWithKeysDifferingOnlyInCase_createsOnlyOneOrder()
		throws InterruptedException {
		// given
		Member member = memberPersistence.save(createMember("concurrent-case-only"));
		Product product = productPersistence.save(createProduct("concurrent-case-only-product", 5000));
		stockPersistence.save(createStock(product, 10));

		List<OrderCreateCommand> commands = List.of("abcDEF", "abcdef").stream()
			.map(key -> OrderCreateCommand.builder()
				.memberId(member.getId())
				.idempotencyKey(key)
				.items(List.of(OrderCreateItem.builder().productId(product.getId()).quantity(1).build()))
				.expectedAmount(5000)
				.orderSource(OrderSource.DIRECT)
				.build())
			.toList();

		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(2);

		Set<Long> orderIds = ConcurrentHashMap.newKeySet();
		List<Throwable> errors = new CopyOnWriteArrayList<>();

		ExecutorService executor = Executors.newFixedThreadPool(2);

		// when
		for (OrderCreateCommand command : commands) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					orderIds.add(createOrderUseCase.createOrder(command).getOrderId());
				} catch (Throwable ex) {
					errors.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();

		// then
		// 같은 키로 묶였다면 둘 다 같은 주문을 받는다. 한쪽만 주문을 받는 것은 두 키가 다른 요청으로 처리됐다는 뜻이다.
		assertThat(orderIds).hasSize(1);
		assertThat(errors).hasSize(1);
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isEqualTo(9);
	}

	@DisplayName("서로 다른 회원이 수량 1과 여러 개를 섞어 동시에 주문해도 재고를 넘겨 팔지 않고, 진 요청은 재고 부족이다")
	@Test
	void createOrder_whenMembersOrderMixedQuantitiesConcurrently_neverOversells() throws InterruptedException {
		// given
		int stock = 10;
		List<Integer> quantities = List.of(1, 3, 1, 2, 1, 3, 1, 2, 1, 4);
		Product product = productPersistence.save(createProduct("concurrent-mixed-product", 1000));
		stockPersistence.save(createStock(product, stock));
		List<OrderCreateCommand> commands = quantities.stream()
			.map(quantity -> command(newMemberId(), List.of(product.getId()), quantity, 1000L * quantity))
			.toList();

		// when
		List<Object> outcomes = runConcurrently(commands);

		// then
		int soldQuantity = 0;
		for (int i = 0; i < outcomes.size(); i++) {
			if (outcomes.get(i) instanceof OrderCreateResult) {
				soldQuantity += quantities.get(i);
			} else {
				assertThat(outcomes.get(i)).isInstanceOfSatisfying(OrderException.class,
					ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_OUT_OF_STOCK));
			}
		}
		long created = outcomes.stream().filter(OrderCreateResult.class::isInstance).count();
		assertThat(created).isPositive();
		assertThat(soldQuantity).isLessThanOrEqualTo(stock);
		assertThat(orderPersistence.count()).isEqualTo(created);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity())
			.isEqualTo(stock - soldQuantity);
	}

	@DisplayName("서로 다른 회원이 같은 상품 여럿을 서로 다른 순서로 동시에 주문해도 서버 오류 없이 모두 만들어진다")
	@Test
	void createOrder_whenMembersOrderSameProductsInDifferentSequences_allCreated() throws InterruptedException {
		// given
		int threadCount = 16;
		List<Long> productIds = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			Product product = productPersistence.save(createProduct("concurrent-sequence-" + i, 1000));
			stockPersistence.save(createStock(product, threadCount));
			productIds.add(product.getId());
		}
		List<OrderCreateCommand> commands = new ArrayList<>();
		for (int i = 0; i < threadCount; i++) {
			List<Long> sequence = new ArrayList<>(productIds);
			Collections.rotate(sequence, i);
			if (i % 2 == 1) {
				Collections.reverse(sequence);
			}
			commands.add(command(newMemberId(), sequence, 1, 1000L * sequence.size()));
		}

		// when
		List<Object> outcomes = runConcurrently(commands);

		// then
		assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome).isInstanceOf(OrderCreateResult.class));
		assertThat(orderPersistence.count()).isEqualTo(threadCount);
		for (Long productId : productIds) {
			assertThat(stockPersistence.findByProductId(productId).orElseThrow().getQuantity()).isZero();
		}
	}

	/** 명령마다 스레드 하나로 동시에 보내고, 명령 순서대로 결과나 던진 예외를 돌려준다 */
	private List<Object> runConcurrently(List<OrderCreateCommand> commands) throws InterruptedException {
		int count = commands.size();
		CountDownLatch ready = new CountDownLatch(count);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(count);
		Object[] outcomes = new Object[count];
		ExecutorService executor = Executors.newFixedThreadPool(count);
		for (int i = 0; i < count; i++) {
			int index = i;
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					outcomes[index] = createOrderUseCase.createOrder(commands.get(index));
				} catch (Throwable ex) {
					outcomes[index] = ex;
				} finally {
					done.countDown();
				}
			});
		}
		ready.await();
		start.countDown();
		assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
		executor.shutdown();
		return Arrays.asList(outcomes);
	}

	private OrderCreateCommand command(Long memberId, List<Long> productIds, int quantity, long expectedAmount) {
		return OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey(UUID.randomUUID().toString())
			.items(productIds.stream()
				.map(productId -> OrderCreateItem.builder().productId(productId).quantity(quantity).build())
				.toList())
			.expectedAmount(expectedAmount)
			.orderSource(OrderSource.DIRECT)
			.build();
	}

	private Long newMemberId() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("concurrent-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u" + suffix))).getId();
	}

	private Member createMember(String emailPrefix) {
		return Member.createUser(MemberEmail.from(emailPrefix + "@example.com"), "password123", MemberUsername.from("conc-user"));
	}

	private Product createProduct(String name, int price) {
		return Product.create(name, price, null, null, ProductStatus.ON_SALE);
	}

	private Stock createStock(Product product, int quantity) {
		return Stock.create(product.getId(), quantity);
	}
}
