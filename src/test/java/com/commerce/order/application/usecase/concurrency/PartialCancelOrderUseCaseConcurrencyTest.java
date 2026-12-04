package com.commerce.order.application.usecase.concurrency;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 부분취소 요청이 겹칠 때 지켜야 하는 것을 실제 DB 위에서 확인한다. 수량 축은 주문 행 잠금이, 금액 축은
 * 결제 행의 낙관 락이 지키는데 둘 다 트랜잭션 경계와 잠금이 진짜일 때만 성립하므로 협력 객체를 대역으로
 * 바꾸면 경합의 무대가 사라진다. 잠금 뒤에 품목을 지연 로딩으로 읽는 경로도 그대로 지난다 — 품목을 미리
 * 적재하면 앞 요청이 커밋한 취소수량을 읽는지가 확인되지 않는다.
 *
 * <p>어느 요청이 먼저 처리되는지는 단언하지 않는다. 그것은 타이밍에 달려 있고 지켜야 하는 것은 성공한
 * 것만 반영된 최종 상태가 어느 순서에서도 같다는 점이다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class PartialCancelOrderUseCaseConcurrencyTest {

	private static final int APPLE_UNIT_PRICE = 10_000;
	private static final int PEAR_UNIT_PRICE = 20_000;
	private static final int APPLE_QUANTITY = 3;
	private static final int PEAR_QUANTITY = 1;
	private static final int THREADS = 2;

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	// ── 수량 축 — 주문 행 잠금이 지킨다 ──

	@DisplayName("서로 다른 품목을 동시에 취소하면 성공한 것만 반영되고 거절된 요청은 자국을 남기지 않는다")
	@Test
	void cancel_whenDifferentItemsRace_appliesOnlySucceededRequests() throws InterruptedException {
		BaseOrder base = baseOrder();

		Race race = runConcurrently(index -> index == 0
			? cancel(base, "race-apple", List.of(new OrderCancelLine(base.appleItemId(), 1)))
			: cancel(base, "race-pear", List.of(new OrderCancelLine(base.pearItemId(), 1))));

		assertThat(race.unexpected).isEmpty();
		assertThat(race.succeeded).isNotEmpty();
		assertRejectedByPaymentRowContention(race);

		int apple = race.succeeded.containsKey(0) ? 1 : 0;
		int pear = race.succeeded.containsKey(1) ? 1 : 0;
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(apple);
		assertThat(orderPersistence.getCancelledQuantity(base.pearItemId())).isEqualTo(pear);
		assertThat(appleStock(base)).isEqualTo(apple);
		assertThat(pearStock(base)).isEqualTo(pear);
		assertThat(refundPersistence.findAll()).hasSize(apple + pear);
		assertThat(reload(base).getRefundOpenedAmount())
			.isEqualTo(apple * APPLE_UNIT_PRICE + pear * PEAR_UNIT_PRICE);
	}

	@DisplayName("같은 품목의 마지막 잔여를 동시에 취소하면 하나만 성공해 취소수량이 주문수량을 넘지 않는다")
	@Test
	void cancel_whenLastRemainingOfSameItemRaces_keepsTotalWithinOrderedQuantity() throws InterruptedException {
		BaseOrder base = baseOrder();
		// 사과 잔여를 1로 만든다.
		cancel(base, "seed-apple", List.of(new OrderCancelLine(base.appleItemId(), APPLE_QUANTITY - 1)));

		Race race = runConcurrently(index ->
			cancel(base, "last-apple-" + index, List.of(new OrderCancelLine(base.appleItemId(), 1))));

		assertThat(race.unexpected).isEmpty();
		assertThat(race.succeeded).hasSize(1);
		// 진 쪽이 잔여 초과로 걸린다는 것은 앞 요청이 커밋한 취소수량을 읽었다는 뜻이다. 낡은 값을 읽었다면
		// 여기를 지나 결제 행 경합에서야 걸린다.
		assertThat(race.rejected.values()).allSatisfy(rejection -> assertThat(rejection)
			.isInstanceOf(OrderException.class)
			.extracting(ex -> ((OrderException) ex).getErrorCode())
			.isEqualTo(OrderErrorCode.ORDER_CANCEL_QUANTITY_EXCEEDED));
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(APPLE_QUANTITY);
		assertThat(appleStock(base)).isEqualTo(APPLE_QUANTITY);
		assertThat(refundPersistence.findAll()).hasSize(2);
	}

	@DisplayName("마지막 잔여를 서로 다른 품목에서 동시에 취소해도 주문 전이는 한 번만 일어난다")
	@Test
	void cancel_whenLastRemainingOfEachItemRaces_transitionsOrderOnce() throws InterruptedException {
		BaseOrder base = baseOrder();
		// 사과 잔여도 배 잔여도 1로 만든다.
		cancel(base, "seed-apple", List.of(new OrderCancelLine(base.appleItemId(), APPLE_QUANTITY - 1)));

		Race race = runConcurrently(index -> index == 0
			? cancel(base, "last-apple", List.of(new OrderCancelLine(base.appleItemId(), 1)))
			: cancel(base, "last-pear", List.of(new OrderCancelLine(base.pearItemId(), 1))));

		assertThat(race.unexpected).isEmpty();
		assertThat(race.succeeded).isNotEmpty();
		assertRejectedByPaymentRowContention(race);

		if (race.succeeded.size() == THREADS) {
			assertThat(orderPersistence.getOrderStatusById(base.orderId())).isEqualTo(OrderStatus.CANCELED);
			// 마지막 잔여를 지운 요청 하나만 전이를 답으로 들고 온다.
			assertThat(race.succeeded.values().stream()
				.filter(result -> result.getStatus() == OrderStatus.CANCELED)
				.count()).isEqualTo(1);
		} else {
			// 거절된 쪽의 잔여가 남아 주문은 결제완료를 유지한다.
			assertThat(orderPersistence.getOrderStatusById(base.orderId())).isEqualTo(OrderStatus.PAID);
			assertThat(orderPersistence.getCancelledQuantity(base.appleItemId()))
				.isEqualTo(race.succeeded.containsKey(0) ? APPLE_QUANTITY : APPLE_QUANTITY - 1);
			assertThat(orderPersistence.getCancelledQuantity(base.pearItemId()))
				.isEqualTo(race.succeeded.containsKey(1) ? PEAR_QUANTITY : 0);
		}
	}

	// ── 헬퍼 ──

	private Race runConcurrently(IntFunction<OrderCancelResult> request) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		Race race = new Race();
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			int index = i;
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					race.succeeded.put(index, request.apply(index));
				} catch (RuntimeException ex) {
					race.rejected.put(index, ex);
				} catch (Exception ex) {
					race.unexpected.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();
		return race;
	}

	private void assertRejectedByPaymentRowContention(Race race) {
		assertThat(race.rejected.values()).allSatisfy(rejection ->
			assertThat(rejection).isInstanceOf(OptimisticLockingFailureException.class));
	}

	private OrderCancelResult cancel(BaseOrder base, String idempotencyKey, List<OrderCancelLine> lines) {
		return cancelOrderUseCase.cancel(base.memberId(), base.orderId(), idempotencyKey, lines);
	}

	private Payment reload(BaseOrder base) {
		return paymentPersistence.findById(base.paymentId()).orElseThrow();
	}

	private int appleStock(BaseOrder base) {
		return stockPersistence.findByProductId(base.appleProductId()).orElseThrow().getQuantity();
	}

	private int pearStock(BaseOrder base) {
		return stockPersistence.findByProductId(base.pearProductId()).orElseThrow().getQuantity();
	}

	/** 1만원 사과 3개와 2만원 배 1개로 이루어진 기준 주문. 전액 승인이 끝났고 두 상품의 재고는 0이다 */
	private BaseOrder baseOrder() {
		int suffix = ++uniqueSuffix;
		Member member = memberPersistence.save(Member.createUser(
			MemberEmail.from("partial-race-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5))));
		Product apple = productPersistence.save(product(APPLE_UNIT_PRICE));
		Product pear = productPersistence.save(product(PEAR_UNIT_PRICE));

		Order order = Order.create(member.getId());
		order.addOrderItem(apple.getId(), APPLE_QUANTITY, APPLE_UNIT_PRICE);
		order.addOrderItem(pear.getId(), PEAR_QUANTITY, PEAR_UNIT_PRICE);
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);
		stockPersistence.save(Stock.create(apple.getId(), 0));
		stockPersistence.save(Stock.create(pear.getId(), 0));

		int totalPrice = savedOrder.getTotalPrice();
		Payment payment = Payment.start(savedOrder.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-partial-" + suffix, "idem-partial-" + suffix, totalPrice);
		payment.markInProgress("pg-payment-partial-" + suffix, LocalDateTime.now());
		payment.succeed(approvalOf(payment, totalPrice, "pg-tx-partial-" + suffix));
		Payment savedPayment = paymentPersistence.save(payment);

		return new BaseOrder(member.getId(), savedOrder.getId(), savedPayment.getId(),
			apple.getId(), pear.getId(),
			savedOrder.getOrderItems().get(0).getId(), savedOrder.getOrderItems().get(1).getId());
	}

	private Product product(int price) {
		return Product.create("상품-" + UUID.randomUUID().toString().substring(0, 6),
			price, null, null, ProductStatus.ON_SALE);
	}

	private record BaseOrder(
		Long memberId, Long orderId, Long paymentId,
		Long appleProductId, Long pearProductId, Long appleItemId, Long pearItemId) {
	}

	/** 겹쳐 들어간 요청들이 각각 어떻게 끝났나. 어느 쪽이 이겼는지가 아니라 성공한 조합이 무엇인지를 담는다 */
	private static class Race {
		private final Map<Integer, OrderCancelResult> succeeded = new ConcurrentHashMap<>();
		private final Map<Integer, RuntimeException> rejected = new ConcurrentHashMap<>();
		private final ConcurrentLinkedQueue<Exception> unexpected = new ConcurrentLinkedQueue<>();
	}
}
