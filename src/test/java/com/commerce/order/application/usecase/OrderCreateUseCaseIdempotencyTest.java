package com.commerce.order.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class, ProductPersistenceTestSupport.class, StockPersistenceTestSupport.class, OrderPersistenceTestSupport.class})
class OrderCreateUseCaseIdempotencyTest {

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

	@DisplayName("같은 멱등키로 재요청하면 주문이 중복 생성되지 않는다")
	@Test
	void createOrder_whenSameIdempotencyKey_returnSameOrder() {
		// given
		Member member = memberPersistence.save(createMember("order-idempotency"));
		Product product = productPersistence.save(createProduct("product-1", 1000));
		stockPersistence.save(createStock(product, 10));

		OrderCreateCommand command = OrderCreateCommand.builder()
			.memberId(member.getId())
			.idempotencyKey("idem-key")
			.items(List.of(OrderCreateItem.builder().productId(product.getId()).quantity(2).build()))
			.expectedAmount(2000)
			.orderSource(OrderSource.DIRECT)
			.build();

		// when
		OrderCreateResult first = createOrderUseCase.createOrder(command);
		OrderCreateResult second = createOrderUseCase.createOrder(command);

		// then
		assertThat(first.getOrderId()).isEqualTo(second.getOrderId());
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(orderPersistence.countItems()).isEqualTo(1);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity())
			.isEqualTo(8);
	}

	@DisplayName("동시에 같은 멱등키로 요청하면 처리 중이라는 거부 없이 둘 다 같은 주문을 받는다")
	@Test
	void createOrder_whenConcurrentSameIdempotencyKey_bothReceiveSameOrder() throws Exception {
		// given
		Member member = memberPersistence.save(createMember("order-concurrent"));
		Product product = productPersistence.save(createProduct("product-concurrent", 1000));
		stockPersistence.save(createStock(product, 10));

		OrderCreateCommand command = OrderCreateCommand.builder()
			.memberId(member.getId())
			.idempotencyKey("concurrent-key")
			.items(List.of(OrderCreateItem.builder().productId(product.getId()).quantity(2).build()))
			.expectedAmount(2000)
			.orderSource(OrderSource.DIRECT)
			.build();

		CyclicBarrier barrier = new CyclicBarrier(2);
		ExecutorService executor = Executors.newFixedThreadPool(2);

		// when
		Future<OrderCreateResult> future1 = executor.submit(() -> {
			barrier.await();
			return createOrderUseCase.createOrder(command);
		});
		Future<OrderCreateResult> future2 = executor.submit(() -> {
			barrier.await();
			return createOrderUseCase.createOrder(command);
		});
		OrderCreateResult first = future1.get();
		OrderCreateResult second = future2.get();
		executor.shutdown();

		// then
		assertThat(second.getOrderId()).isEqualTo(first.getOrderId());
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity())
			.isEqualTo(8);
	}

	@DisplayName("대소문자만 다른 멱등키로 차례로 요청하면 주문이 따로 생긴다")
	@Test
	void createOrder_whenKeyDiffersOnlyInCase_createsAnotherOrder() {
		// given
		Member member = memberPersistence.save(createMember("order-case-only"));
		Product product = productPersistence.save(createProduct("product-case-only", 1000));
		stockPersistence.save(createStock(product, 10));
		OrderCreateResult first = createOrderUseCase.createOrder(createCommand(member, product, "abcDEF"));
		orderPersistence.completePayment(first.getOrderId());

		// when
		OrderCreateResult second = createOrderUseCase.createOrder(createCommand(member, product, "abcdef"));

		// then
		assertThat(second.getOrderId()).isNotEqualTo(first.getOrderId());
		assertThat(orderPersistence.count()).isEqualTo(2);
	}

	@DisplayName("악센트만 다른 멱등키로 차례로 요청하면 주문이 따로 생긴다")
	@Test
	void createOrder_whenKeyDiffersOnlyInAccent_createsAnotherOrder() {
		// given
		Member member = memberPersistence.save(createMember("order-accent-only"));
		Product product = productPersistence.save(createProduct("product-accent-only", 1000));
		stockPersistence.save(createStock(product, 10));
		OrderCreateResult first = createOrderUseCase.createOrder(createCommand(member, product, "abcdef"));
		orderPersistence.completePayment(first.getOrderId());

		// when
		OrderCreateResult second = createOrderUseCase.createOrder(createCommand(member, product, "abcdéf"));

		// then
		assertThat(second.getOrderId()).isNotEqualTo(first.getOrderId());
		assertThat(orderPersistence.count()).isEqualTo(2);
	}

	/** 수량 1개 바로 주문. 한 회원에게 결제 전 주문은 하나라 차례로 보내는 테스트는 앞 주문을 결제 완료로 내보낸다 */
	private OrderCreateCommand createCommand(Member member, Product product, String idempotencyKey) {
		return OrderCreateCommand.builder()
			.memberId(member.getId())
			.idempotencyKey(idempotencyKey)
			.items(List.of(OrderCreateItem.builder().productId(product.getId()).quantity(1).build()))
			.expectedAmount(1000)
			.orderSource(OrderSource.DIRECT)
			.build();
	}

	private Member createMember(String emailPrefix) {
		return Member.createUser(MemberEmail.from(emailPrefix + "@example.com"), "password123", MemberUsername.from("uorder"));
	}

	private Product createProduct(String name, int price) {
		return Product.create(name, price, null, null, ProductStatus.ON_SALE);
	}

	private Stock createStock(Product product, int quantity) {
		return Stock.create(product.getId(), quantity);
	}
}
