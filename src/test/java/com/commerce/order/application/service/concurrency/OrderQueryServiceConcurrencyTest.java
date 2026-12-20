package com.commerce.order.application.service.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderHistoryResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.RefundSummaryResult;
import com.commerce.order.application.port.OrderHistoryPaymentReader;
import com.commerce.order.application.service.CancelPaidOrderService;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderHistoryStatus;
import com.commerce.order.domain.OrderRefundSummary;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 주문 내역 응답 하나의 구분, 취소된 수량, 환불 요약이 같은 때의 값인지 실제 DB 위에서 확인한다. 조회는 주문·결제
 * 시도·환불을 여러 쿼리로 읽으므로, 쓰기 커밋이 그 읽기 사이에 끼면 한 응답에 커밋 전 값과 뒤 값이 섞일 수 있다.
 *
 * <p>조회가 결제 사실을 읽기 직전에 세워 두고 그 사이 취소나 받아들이지 않음 확정을 커밋한 뒤 조회를 이어 간다. 순서만
 * 이 시험이 잡고, 읽는 값은 진짜 adapter가 DB에서 읽는다. 커밋이 반드시 두 읽기 사이에 끼므로 겹침을 우연에 맡기지
 * 않는다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class
})
class OrderQueryServiceConcurrencyTest {

	private static final long MEMBER_ID = 1L;
	private static final int APPLE_PRICE = 1_000;
	private static final int PEAR_PRICE = 3_000;

	/** 세워 둘 조회를 이 이름의 스레드로 돌려, 대역이 그 조회만 세워 두게 한다 */
	private static final String PAUSED_QUERY = "order-query-paused-query";

	private static final long WAIT_SECONDS = 10;

	@Autowired
	private OrderQueryService orderQueryService;

	@Autowired
	private CancelPaidOrderService cancelPaidOrderService;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private PaymentApprovalService paymentApprovalService;

	/** 조회가 결제 사실을 읽는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private OrderHistoryPaymentReader orderHistoryPaymentReader;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			refundPersistence, paymentPersistence, orderPersistence, stockPersistence, productPersistence);
	}

	// ── 일부 취소가 조회의 두 읽기 사이에 커밋된다 ──

	@DisplayName("목록이 주문을 읽은 뒤 일부 취소가 커밋돼도 그 응답의 취소 환불은 취소 전 값이고, 다음 목록에 취소가 보인다")
	@Test
	void getMyOrders_whenPartialCancelCommitsBetweenReads_returnsValuesBeforeCancel() throws InterruptedException {
		// given
		Order order = paidOrder();

		// when
		Query<OrderListResult> query = queryWhilePaused(
			() -> orderQueryService.getMyOrders(MEMBER_ID, null, 10),
			() -> cancelOneApple(order));

		// then
		query.assertRanAcrossCommit();
		OrderHistoryResult entry = onlyEntry(query.result.get());
		assertThat(entry.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(entry.cancelRefund()).isNull();

		OrderHistoryResult next = onlyEntry(orderQueryService.getMyOrders(MEMBER_ID, null, 10));
		assertThat(next.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(next.cancelRefund()).isEqualTo(pendingRefund(APPLE_PRICE));
	}

	@DisplayName("주문 상세가 주문을 읽은 뒤 일부 취소가 커밋돼도 그 응답의 취소된 수량과 취소 환불이 둘 다 취소 전 값이고, 다음 조회에 둘 다 취소 뒤 값이 보인다")
	@Test
	void getMyOrder_whenPartialCancelCommitsBetweenReads_returnsValuesBeforeCancel() throws InterruptedException {
		// given
		Order order = paidOrder();

		// when
		Query<OrderHistoryDetailResult> query = queryWhilePaused(
			() -> orderQueryService.getMyOrder(MEMBER_ID, order.getId()),
			() -> cancelOneApple(order));

		// then
		query.assertRanAcrossCommit();
		OrderHistoryDetailResult detail = query.result.get();
		assertThat(detail.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(cancelledQuantities(detail)).containsExactly(0, 0);
		assertThat(detail.cancelRefund()).isNull();

		OrderHistoryDetailResult next = orderQueryService.getMyOrder(MEMBER_ID, order.getId());
		assertThat(next.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(cancelledQuantities(next)).containsExactly(1, 0);
		assertThat(next.cancelRefund()).isEqualTo(pendingRefund(APPLE_PRICE));
	}

	// ── 확인 중인 시도의 받아들이지 않음 확정이 조회의 두 읽기 사이에 커밋된다 ──

	@DisplayName("목록이 주문을 읽은 뒤 확인 중인 시도의 받아들이지 않음이 커밋돼도 그 응답은 확인 중이고 불성립 환불이 없으며, 다음 목록은 결제 불성립과 불성립 환불을 함께 보인다")
	@Test
	void getMyOrders_whenRejectionCommitsBetweenReads_returnsValuesBeforeRejection() throws InterruptedException {
		// given
		Order order = savedOrder();
		Payment payment = pendingAttempt(order);
		long approvedAmount = order.getTotalPrice() + 500;

		// when
		Query<OrderListResult> query = queryWhilePaused(
			() -> orderQueryService.getMyOrders(MEMBER_ID, null, 10),
			() -> reject(order, payment, approvedAmount));

		// then
		query.assertRanAcrossCommit();
		OrderHistoryResult entry = onlyEntry(query.result.get());
		assertThat(entry.historyStatus()).isEqualTo(OrderHistoryStatus.PENDING);
		assertThat(entry.rejectedRefund()).isNull();

		OrderHistoryResult next = onlyEntry(orderQueryService.getMyOrders(MEMBER_ID, null, 10));
		assertThat(next.historyStatus()).isEqualTo(OrderHistoryStatus.REJECTED);
		assertThat(next.rejectedRefund()).isEqualTo(pendingRefund(approvedAmount));
	}

	@DisplayName("주문 상세가 주문을 읽은 뒤 확인 중인 시도의 받아들이지 않음이 커밋돼도 그 응답은 확인 중이고 불성립 환불이 없으며, 다음 조회는 결제 불성립과 불성립 환불을 함께 보인다")
	@Test
	void getMyOrder_whenRejectionCommitsBetweenReads_returnsValuesBeforeRejection() throws InterruptedException {
		// given
		Order order = savedOrder();
		Payment payment = pendingAttempt(order);
		long approvedAmount = order.getTotalPrice() + 500;

		// when
		Query<OrderHistoryDetailResult> query = queryWhilePaused(
			() -> orderQueryService.getMyOrder(MEMBER_ID, order.getId()),
			() -> reject(order, payment, approvedAmount));

		// then
		query.assertRanAcrossCommit();
		OrderHistoryDetailResult detail = query.result.get();
		assertThat(detail.historyStatus()).isEqualTo(OrderHistoryStatus.PENDING);
		assertThat(detail.rejectedRefund()).isNull();

		OrderHistoryDetailResult next = orderQueryService.getMyOrder(MEMBER_ID, order.getId());
		assertThat(next.historyStatus()).isEqualTo(OrderHistoryStatus.REJECTED);
		assertThat(next.rejectedRefund()).isEqualTo(pendingRefund(approvedAmount));
	}

	// ── 순서 통제 ──

	/**
	 * 조회를 결제 사실 읽기 직전에 세워 둔 채 상대를 커밋시키고 조회를 마저 진행시킨다. 목록은 주문 번호와 주문을 읽은
	 * 뒤, 주문 상세는 주문을 읽은 뒤가 그 자리다. 상대가 끝난 뒤에야 조회가 이어지므로 커밋이 늘 두 읽기 사이에 낀다.
	 */
	private <T> Query<T> queryWhilePaused(Supplier<T> read, Runnable counterpart) throws InterruptedException {
		Pause pause = new Pause();
		willAnswer(pause::waitThenCallReal).given(orderHistoryPaymentReader).findFactsByOrderIds(any());

		Query<T> query = new Query<>();
		Thread thread = new Thread(() -> {
			try {
				query.result.set(read.get());
			} catch (Throwable ex) {
				query.thrown.set(ex);
			}
		}, PAUSED_QUERY);
		thread.start();

		assertThat(pause.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		counterpart.run();
		pause.resume.countDown();
		thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		query.finished.set(!thread.isAlive());
		query.paused.set(pause.resumedBySignal.get());
		return query;
	}

	private static boolean isPausedQuery() {
		return PAUSED_QUERY.equals(Thread.currentThread().getName());
	}

	private static final class Pause {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch resume = new CountDownLatch(1);
		/** 창이 실제로 열렸는지. 세워 둔 조회가 신호를 못 받고 그냥 지나가면 커밋이 사이에 끼지 않는다 */
		private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);

		private Object waitThenCallReal(InvocationOnMock invocation) throws Throwable {
			if (isPausedQuery() && reached.getCount() > 0) {
				reached.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return invocation.callRealMethod();
		}
	}

	private static final class Query<T> {

		private final AtomicReference<T> result = new AtomicReference<>();
		private final AtomicReference<Throwable> thrown = new AtomicReference<>();
		private final AtomicBoolean paused = new AtomicBoolean(false);
		private final AtomicBoolean finished = new AtomicBoolean(false);

		/** 조회가 멈춤 자리에 닿아 신호로 다시 움직였고, 오류 없이 끝났다 */
		private void assertRanAcrossCommit() {
			assertThat(paused).isTrue();
			assertThat(finished).isTrue();
			assertThat(thrown.get()).isNull();
			assertThat(result.get()).isNotNull();
		}
	}

	// ── 헬퍼 ──

	/** 사과 2개와 배 1개의 결제 전 주문. 품목 순서는 사과, 배다 */
	private Order savedOrder() {
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		return orderPersistence.saveAndFlush(directOrder(MEMBER_ID, line(apple, 2, APPLE_PRICE), line(pear, 1, PEAR_PRICE)));
	}

	private Order paidOrder() {
		Order order = savedOrder();
		Payment payment = pendingAttempt(order);
		paymentApprovalService.complete(payment.getId(), order.getId(),
			approvalOf(payment, order.getTotalPrice(), "pg-tx-" + payment.getId()));
		return order;
	}

	/** 승인을 요청해 결과를 기다리는 확인 중인 시도 */
	private Payment pendingAttempt(Order order) {
		int suffix = ++uniqueSuffix;
		Payment started = paymentPersistence.save(Payment.start(order.getId(), MEMBER_ID, PaymentPg.TOSSPAYMENTS,
			"PK-history-" + suffix, "IDEM-history-" + suffix, order.getTotalPrice()));
		return paymentService.markInProgress(started.getId(), "pg-payment-" + started.getId(), LocalDateTime.now());
	}

	/** 주문 금액과 다른 승인이 드러나 그 시도를 받아들이지 않고 승인 금액만큼 환불을 연다 */
	private void reject(Order order, Payment payment, long approvedAmount) {
		paymentApprovalService.complete(payment.getId(), order.getId(),
			approvalOf(payment, approvedAmount, "pg-tx-" + payment.getId()));
	}

	private void cancelOneApple(Order order) {
		Long appleItemId = orderPersistence.findItemIds(order.getId()).getFirst();
		cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, order.getId(), "cancel-" + (++uniqueSuffix),
			List.of(new OrderCancelLine(appleItemId, 1)));
	}

	private Long product(String name, int price) {
		Product saved = productPersistence.save(Product.create(name, price, name, null, ProductStatus.ON_SALE));
		stockPersistence.save(Stock.create(saved.getId(), 100));
		return saved.getId();
	}

	private static OrderHistoryResult onlyEntry(OrderListResult page) {
		assertThat(page.orders()).hasSize(1);
		return page.orders().getFirst();
	}

	private static List<Integer> cancelledQuantities(OrderHistoryDetailResult detail) {
		return detail.items().stream().map(OrderItemResult::cancelledQuantity).toList();
	}

	private static RefundSummaryResult pendingRefund(long amount) {
		return new RefundSummaryResult(amount, OrderRefundSummary.Status.PENDING);
	}
}
