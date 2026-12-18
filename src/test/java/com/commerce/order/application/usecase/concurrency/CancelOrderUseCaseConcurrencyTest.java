package com.commerce.order.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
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
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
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
 * 주문 취소에 요청이 겹칠 때의 불변식을 확인한다. 주문 행 락과 취소 멱등 키 유일 제약이 이 방어의
 * 전부라 실제 DB 위에서만 거동이 재현된다.
 *
 * <p>어느 쪽이 이기는지는 단언하지 않는다. 승자는 타이밍에 달려 있고, 지켜야 하는 것은 환불이 하나라는
 * 불변식과 진 요청도 계약의 답을 받는다는 것이다.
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
class CancelOrderUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 10_000;
	private static final int THREADS = 2;

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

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

	private FakePaymentGateway pg;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUpPg() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	@DisplayName("같은 취소 멱등 키로 주문 취소가 동시에 와도 환불이 하나이고 모두 같은 환불 금액을 받으며 결제사 취소는 많아야 하나다")
	@Test
	void cancel_whenSameIdempotencyKeyRaces_createsSingleRefund() throws InterruptedException {
		Fixture fixture = paidOrder();

		Outcome outcome = runConcurrently(index ->
			cancelOrderUseCase.cancel(fixture.memberId(), fixture.orderId(), "same-cancel-key", List.of()));

		assertThat(outcome.unexpected).isEmpty();
		assertThat(outcome.rejections).isEmpty();
		assertThat(outcome.successes).hasSize(THREADS)
			.allSatisfy(result -> assertThat(result.getRefundedAmount()).isEqualTo(UNIT_PRICE));
		assertThat(refundPersistence.findAll()).hasSize(1);
		assertThat(orderPersistence.getOrderStatusById(fixture.orderId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSizeLessThanOrEqualTo(1);
	}

	@DisplayName("품목을 고르지 않은 취소가 서로 다른 취소 멱등 키로 동시에 와도 환불이 하나이고 진 쪽은 취소할 수 없다는 답을 받으며 결제사 취소 금액 합이 승인 금액을 넘지 않는다")
	@Test
	void cancel_whenTwoRequestsRaceOnSameOrder_createsSingleRefund() throws InterruptedException {
		Fixture fixture = paidOrder();

		Outcome outcome = runConcurrently(index ->
			cancelOrderUseCase.cancel(fixture.memberId(), fixture.orderId(), "cancel-key-" + index, List.of()));

		assertThat(outcome.unexpected).isEmpty();
		assertThat(outcome.successes).hasSize(1);
		assertThat(outcome.rejections).singleElement()
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELLABLE));
		assertThat(refundPersistence.findAll()).hasSize(1);

		// 돌려주기로 한 금액이 승인 금액을 넘지 않는다.
		Payment payment = paymentPersistence.findById(fixture.paymentId()).orElseThrow();
		assertThat(payment.getRefundOpenedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(pg.pgCancels(fixture.pgPaymentKey()).stream()
			.filter(FakePgCancel::done).mapToLong(FakePgCancel::amount).sum())
			.isLessThanOrEqualTo(payment.getApprovedAmount());
	}

	// ── 헬퍼 ──

	private Outcome runConcurrently(IntFunction<OrderCancelResult> sender) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		Outcome outcome = new Outcome();
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			int index = i;
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					outcome.successes.add(sender.apply(index));
				} catch (RuntimeException ex) {
					outcome.rejections.add(ex);
				} catch (Exception ex) {
					outcome.unexpected.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();
		return outcome;
	}

	private Fixture paidOrder() {
		int suffix = ++uniqueSuffix;
		Member member = memberPersistence.save(Member.createUser(
			MemberEmail.from("cancel-race-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5))));
		Product product = productPersistence.save(Product.create(
			"상품-" + UUID.randomUUID().toString().substring(0, 6), UNIT_PRICE, null, null, ProductStatus.ON_SALE));

		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);
		stockPersistence.save(Stock.create(product.getId(), 0));

		Payment payment = Payment.start(savedOrder.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-race-" + suffix, "idem-race-" + suffix, UNIT_PRICE);
		payment.markInProgress("pg-payment-race-" + suffix, LocalDateTime.now());
		payment.succeed(approvalOf(payment, UNIT_PRICE, "pg-tx-race-" + suffix));
		Payment savedPayment = paymentPersistence.save(payment);
		pg.registerPayment(savedPayment.getPgPaymentKey(), UNIT_PRICE);

		return new Fixture(member.getId(), savedOrder.getId(), savedPayment.getId(), savedPayment.getPgPaymentKey());
	}

	private record Fixture(Long memberId, Long orderId, Long paymentId, String pgPaymentKey) {
	}

	private static class Outcome {
		private final List<OrderCancelResult> successes = new CopyOnWriteArrayList<>();
		private final ConcurrentLinkedQueue<RuntimeException> rejections = new ConcurrentLinkedQueue<>();
		private final ConcurrentLinkedQueue<Exception> unexpected = new ConcurrentLinkedQueue<>();
	}
}
