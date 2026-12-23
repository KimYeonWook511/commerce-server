package com.commerce.order.application.usecase.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.common.exception.CustomException;
import com.commerce.common.exception.ErrorCode;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.application.usecase.AbandonOrderUseCase;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.domain.OutboxEvent;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.outbox.stock.application.dto.StockRestoreConsumeCommand;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxConsumeService;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.usecase.ChangeStockUseCase;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.repository.StockRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 주문이 바꾸는 재고와 운영자의 재고 변경이 같은 상품에서 겹칠 때, 하나씩 차례로 처리한 것과 같은 답과 이력이
 * 남는지 실제 유스케이스·DB·행 잠금 위에서 확인한다. 순서가 답을 가르는 경우는 앞선 요청을 재고 행을 잠근 직후에
 * 세우고, 뒤 요청이 그 잠금을 기다리는 것을 MySQL의 잠금 대기 정보로 확인한 뒤 잇는다. 재고 저장소는 실제 메서드를
 * 부르는 spy로 감싸 세워 두고 호출을 세는 데만 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class OrderStockChangeConcurrencyTest {

	private static final String EARLIER = "order-stock-earlier-request";
	private static final long WAIT_SECONDS = 10;
	private static final int UNIT_PRICE = 1_000;
	private static final int ROUNDS = 3;

	/** 재고 행의 잠금을 기다리는 트랜잭션 수 */
	private static final String STOCK_ROW_WAITERS = """
		select count(distinct w.requesting_engine_transaction_id)
		from performance_schema.data_lock_waits w
		join performance_schema.data_locks l on l.engine_lock_id = w.requesting_engine_lock_id
		where l.object_name = 'tbl_stock'
		""";

	@Autowired
	private CreateOrderUseCase createOrderUseCase;

	@Autowired
	private AbandonOrderUseCase abandonOrderUseCase;

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@Autowired
	private ChangeStockUseCase changeStockUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private StockRestoreOutboxConsumeService stockRestoreConsumeService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoSpyBean
	private StockRepository stockRepository;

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

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private final CountDownLatch earlierPaused = new CountDownLatch(1);
	private final CountDownLatch resume = new CountDownLatch(1);
	private final AtomicBoolean pauseUsed = new AtomicBoolean(false);
	private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
	}

	@AfterEach
	void tearDown() {
		resume.countDown();
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, memberPersistence, productPersistence,
			stockPersistence, orderPersistence, outboxPersistence
		);
	}

	// ── 주문 생성과 폐기 ─────────────────────────────────────────────

	@DisplayName("재고 3에서 주문 수량 2인 주문 생성이 재고 행을 먼저 잠그면 겹친 폐기 2는 STOCK_NOT_ENOUGH이고 재고는 1, 이력은 하나다")
	@Test
	void createOrder_whenLocksBeforeDisposal_disposalGetsNotEnough() throws Exception {
		Long product = product(3);
		Long buyer = member();

		List<Outcome> outcomes = overlapOnStockRow(
			() -> createOrder(buyer, item(product, 2)),
			() -> changeStock(product, -2, StockChangeReason.DISPOSAL));

		Long orderId = (Long)accepted(outcomes.get(0));
		assertRejected(outcomes.get(1), StockErrorCode.STOCK_NOT_ENOUGH);
		assertThat(quantity(product)).isEqualTo(1);
		assertThat(stockPersistence.findHistories(product)).singleElement().satisfies(history -> {
			assertThat(history.getReason()).isEqualTo(StockChangeReason.ORDER_CREATED);
			assertThat(history.getStockQuantity()).isEqualTo(1);
			assertThat(history.getOrderId()).isEqualTo(orderId);
		});
	}

	@DisplayName("재고 3에서 폐기 2가 재고 행을 먼저 잠그면 겹친 주문 수량 2인 주문 생성은 ORDER_OUT_OF_STOCK이고 재고는 1, 이력은 하나다")
	@Test
	void createOrder_whenLocksAfterDisposal_orderGetsOutOfStock() throws Exception {
		Long product = product(3);
		Long buyer = member();

		List<Outcome> outcomes = overlapOnStockRow(
			() -> changeStock(product, -2, StockChangeReason.DISPOSAL),
			() -> createOrder(buyer, item(product, 2)));

		assertThat(accepted(outcomes.get(0))).isEqualTo(1);
		assertRejected(outcomes.get(1), OrderErrorCode.ORDER_OUT_OF_STOCK);
		assertThat(quantity(product)).isEqualTo(1);
		assertThat(stockPersistence.findHistories(product)).extracting(StockHistory::getReason)
			.containsExactly(StockChangeReason.DISPOSAL);
		assertThat(orderPersistence.count()).isZero();
	}

	// ── 재고 상한에서의 주문 취소와 입고 ─────────────────────────────────────────────

	@DisplayName("재고 999,990에서 주문 취소로 5가 먼저 돌아오면 겹친 입고 10은 STOCK_LIMIT_EXCEEDED이고 재고는 999,995다")
	@Test
	void cancel_whenLocksBeforeInboundNearLimit_inboundGetsLimitExceeded() throws Exception {
		Long product = product(999_995);
		Long buyer = member();
		Long orderId = paidOrder(buyer, item(product, 5));

		List<Outcome> outcomes = overlapOnStockRow(
			() -> cancel(buyer, orderId),
			() -> changeStock(product, 10, StockChangeReason.INBOUND));

		accepted(outcomes.get(0));
		assertRejected(outcomes.get(1), StockErrorCode.STOCK_LIMIT_EXCEEDED);
		assertThat(quantity(product)).isEqualTo(999_995);
		assertThat(stockPersistence.findHistories(product)).extracting(StockHistory::getStockQuantity)
			.containsExactly(999_995, 999_990);
	}

	@DisplayName("재고 999,990에서 입고 10이 먼저 재고 상한을 채워도 겹친 주문 취소의 5는 돌아와 재고가 1,000,005다")
	@Test
	void cancel_whenLocksAfterInboundNearLimit_restoresOverLimit() throws Exception {
		Long product = product(999_995);
		Long buyer = member();
		Long orderId = paidOrder(buyer, item(product, 5));

		List<Outcome> outcomes = overlapOnStockRow(
			() -> changeStock(product, 10, StockChangeReason.INBOUND),
			() -> cancel(buyer, orderId));

		assertThat(accepted(outcomes.get(0))).isEqualTo(1_000_000);
		accepted(outcomes.get(1));
		assertThat(quantity(product)).isEqualTo(1_000_005);
		assertThat(stockPersistence.findHistories(product)).extracting(StockHistory::getStockQuantity)
			.containsExactly(1_000_005, 1_000_000, 999_990);
	}

	// ── 두 상품을 반대 순서로 담은 주문 ─────────────────────────────────────────────

	@DisplayName("두 회원이 같은 두 상품을 반대 순서로 담은 주문이 겹쳐도 데드락 없이 둘 다 만들어지고 상품마다 이력이 두 줄이다")
	@Test
	void createOrder_whenItemsInOppositeOrder_createsBothWithoutDeadlock() throws Exception {
		Long shirt = product(10);
		Long pants = product(10);
		Long firstBuyer = member();
		Long secondBuyer = member();

		List<Outcome> outcomes = overlapOnStockRow(
			() -> createOrder(firstBuyer, item(pants, 1), item(shirt, 1)),
			() -> createOrder(secondBuyer, item(shirt, 1), item(pants, 1)));

		Long firstOrderId = (Long)accepted(outcomes.get(0));
		Long secondOrderId = (Long)accepted(outcomes.get(1));
		// 데드락에 져 처음부터 다시 처리했다면 재고 행을 네 번보다 많이 잠근다.
		then(stockRepository).should(times(4)).findByProductIdWithPessimisticLock(any());
		for (Long product : List.of(shirt, pants)) {
			assertThat(quantity(product)).isEqualTo(8);
			assertThat(stockPersistence.findHistories(product)).extracting(StockHistory::getOrderId)
				.containsExactly(secondOrderId, firstOrderId);
		}
	}

	// ── 섞인 변경 ─────────────────────────────────────────────

	@DisplayName("입고·폐기·주문 생성·주문 취소·기존 주문 포기·재고 복구 메시지가 섞여 겹쳐도 이력의 수가 받아들여진 변경의 수와 같고, 줄마다 덧셈이 맞고, 맨 위 줄이 지금 재고 수량이다")
	@Test
	void changes_whenMixedConcurrently_keepHistoryConsistent() throws Exception {
		for (int round = 0; round < ROUNDS; round++) {
			int initialQuantity = 100;
			Long shirt = product(initialQuantity);
			Long pants = product(initialQuantity);
			Long cancelingBuyer = member();
			Long canceled = paidOrder(cancelingBuyer, item(shirt, 4));
			Long abandoningBuyer = member();
			Long abandoned = createOrder(abandoningBuyer, item(shirt, 3), item(pants, 3));
			StockRestoreConsumeCommand restoreMessage = expiredOrderMessage(item(shirt, 2));
			List<Long> buyers = List.of(member(), member());

			List<Callable<Object>> requests = new ArrayList<>(List.of(
				() -> changeStock(shirt, 10, StockChangeReason.INBOUND),
				() -> changeStock(shirt, 20, StockChangeReason.INBOUND),
				() -> changeStock(shirt, -5, StockChangeReason.DISPOSAL),
				() -> changeStock(shirt, -6, StockChangeReason.DISPOSAL),
				() -> createOrder(buyers.get(0), item(shirt, 1), item(pants, 1)),
				() -> createOrder(buyers.get(1), item(pants, 2), item(shirt, 2)),
				() -> cancel(cancelingBuyer, canceled),
				() -> abandonOrderUseCase.abandon(abandoningBuyer, abandoned),
				() -> abandonOrderUseCase.abandon(abandoningBuyer, abandoned),
				() -> abandonOrderUseCase.abandon(abandoningBuyer, abandoned)));
			int singleOutcomeRequests = requests.size();
			requests.add(() -> consume(restoreMessage));
			requests.add(() -> consume(restoreMessage));

			List<Outcome> outcomes = runTogether(requests);

			outcomes.subList(0, singleOutcomeRequests).forEach(OrderStockChangeConcurrencyTest::accepted);
			// 겹친 같은 메시지 가운데 진 쪽은 처리 기록의 유일 제약에 막혀 실패할 수 있다.
			assertThat(outcomes.subList(singleOutcomeRequests, outcomes.size()))
				.anySatisfy(outcome -> assertThat(outcome.error()).isNull())
				.allSatisfy(outcome -> assertThat(outcome.error()).satisfiesAnyOf(
					error -> assertThat(error).isNull(),
					error -> assertThat(error).isInstanceOf(DataIntegrityViolationException.class)));

			// 준비한 주문 생성 셋에 입고 둘, 폐기 둘, 주문 생성 둘, 취소·포기·만료 하나씩이다.
			assertConsistentHistories(shirt, initialQuantity, 3 + 9);
			assertThat(quantity(shirt)).isEqualTo(initialQuantity + 10 + 20 - 5 - 6 - 1 - 2);
			assertConsistentHistories(pants, initialQuantity, 1 + 3);
			assertThat(quantity(pants)).isEqualTo(initialQuantity - 1 - 2);
			for (Long product : List.of(shirt, pants)) {
				assertThat(stockPersistence.findHistories(product))
					.filteredOn(history -> history.getReason() == StockChangeReason.ORDER_ABANDONED)
					.singleElement().satisfies(history -> assertThat(history.getOrderId()).isEqualTo(abandoned));
			}
		}
	}

	// ── 확인 ─────────────────────────────────────────────

	private static Object accepted(Outcome outcome) {
		assertThat(outcome.error()).isNull();
		return outcome.value();
	}

	private static void assertRejected(Outcome outcome, ErrorCode errorCode) {
		assertThat(outcome.error()).isInstanceOfSatisfying(CustomException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(errorCode));
	}

	/** 이력이 count줄이고, 줄마다 바로 아래 줄의 바뀐 뒤 재고 수량에 바뀐 수량을 더한 값이며, 맨 위가 지금 재고 수량이다 */
	private void assertConsistentHistories(Long productId, int initialQuantity, int count) {
		List<StockHistory> histories = stockPersistence.findHistories(productId);
		assertThat(histories).hasSize(count);
		assertThat(histories.getFirst().getStockQuantity()).isEqualTo(quantity(productId));
		for (int i = 0; i < count; i++) {
			int below = i + 1 < count ? histories.get(i + 1).getStockQuantity() : initialQuantity;
			assertThat(histories.get(i).getStockQuantity()).isEqualTo(below + histories.get(i).getQuantityChange());
		}
	}

	private int quantity(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	// ── 겹치기 ─────────────────────────────────────────────

	/** 앞선 요청을 첫 재고 행을 잠근 직후 세우고, 뒤 요청이 재고 행의 잠금을 기다리는 것을 본 뒤 잇는다 */
	private List<Outcome> overlapOnStockRow(Callable<Object> earlier, Callable<Object> later) throws Exception {
		clearInvocations(stockRepository);
		willAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (Thread.currentThread().getName().equals(EARLIER) && pauseUsed.compareAndSet(false, true)) {
				earlierPaused.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		}).given(stockRepository).findByProductIdWithPessimisticLock(any());

		FutureTask<Outcome> earlierRequest = start(EARLIER, earlier);
		assertThat(earlierPaused.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("앞선 요청이 재고 행을 잠그지 못했다").isTrue();
		FutureTask<Outcome> laterRequest = start("order-stock-later-request", later);
		try (Connection root = TestcontainersSupport.openMySqlRootConnection()) {
			await("뒤 요청이 재고 행의 잠금을 기다리기 시작한다")
				.atMost(Duration.ofSeconds(WAIT_SECONDS))
				.pollInterval(Duration.ofMillis(50))
				.until(() -> count(root, STOCK_ROW_WAITERS) == 1);
		}
		resume.countDown();

		List<Outcome> outcomes = List.of(
			earlierRequest.get(WAIT_SECONDS, TimeUnit.SECONDS), laterRequest.get(WAIT_SECONDS, TimeUnit.SECONDS));
		assertThat(resumedBySignal).as("앞선 요청이 신호를 받기 전에 대기 시간이 지났다").isTrue();
		return outcomes;
	}

	/** 모두 함께 시작하고, 넘긴 순서대로 결과를 돌려준다 */
	private static List<Outcome> runTogether(List<Callable<Object>> requests) throws Exception {
		CountDownLatch ready = new CountDownLatch(requests.size());
		CountDownLatch go = new CountDownLatch(1);
		List<FutureTask<Outcome>> tasks = new ArrayList<>();
		for (Callable<Object> request : requests) {
			tasks.add(start("order-stock-mixed-request", () -> {
				ready.countDown();
				go.await();
				return request.call();
			}));
		}
		ready.await();
		go.countDown();

		List<Outcome> outcomes = new ArrayList<>();
		for (FutureTask<Outcome> task : tasks) {
			outcomes.add(task.get(60, TimeUnit.SECONDS));
		}
		return outcomes;
	}

	private static FutureTask<Outcome> start(String threadName, Callable<Object> request) {
		FutureTask<Outcome> task = new FutureTask<>(() -> {
			try {
				return new Outcome(request.call(), null);
			} catch (Throwable ex) {
				return new Outcome(null, ex);
			}
		});
		new Thread(task, threadName).start();
		return task;
	}

	private static long count(Connection connection, String query) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(query)) {
			resultSet.next();
			return resultSet.getLong(1);
		}
	}

	private record Outcome(Object value, Throwable error) {
	}

	// ── 요청 ─────────────────────────────────────────────

	/** 바뀐 뒤 재고 수량을 돌려준다 */
	private int changeStock(Long productId, int quantityChange, StockChangeReason reason) {
		return changeStockUseCase.change(StockChangeCommand.builder()
			.operatorMemberId(10L)
			.idempotencyKey(UUID.randomUUID().toString())
			.productId(productId)
			.quantityChange(quantityChange)
			.reason(reason)
			.build()).stockQuantity();
	}

	private Long createOrder(Long memberId, OrderCreateItem... items) {
		return createOrderUseCase.createOrder(OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey(UUID.randomUUID().toString())
			.items(List.of(items))
			.expectedAmount(List.of(items).stream().mapToInt(item -> item.getQuantity() * UNIT_PRICE).sum())
			.orderSource(OrderSource.DIRECT)
			.build()).getOrderId();
	}

	/** 남은 수량을 모두 취소한다 */
	private Object cancel(Long memberId, Long orderId) {
		return cancelOrderUseCase.cancel(memberId, orderId, "cancel-" + orderId, List.of());
	}

	private Object consume(StockRestoreConsumeCommand message) {
		stockRestoreConsumeService.consume(message);
		return null;
	}

	// ── 준비 ─────────────────────────────────────────────

	private Long paidOrder(Long memberId, OrderCreateItem item) {
		Long orderId = createOrder(memberId, item);
		PaymentView started = startPaymentUseCase.start(new StartPaymentCommand(
			memberId, orderId, PaymentPg.TOSSPAYMENTS, "pay-" + UUID.randomUUID()));
		approvePaymentUseCase.approve(memberId, started.paymentNumber(), "pk-" + started.paymentNumber(),
			item.getQuantity() * UNIT_PRICE);
		return orderId;
	}

	/** 주문을 만들어 만료하고, 그때 쌓인 재고 복구 이벤트의 메시지를 만든다 */
	private StockRestoreConsumeCommand expiredOrderMessage(OrderCreateItem item) {
		Long orderId = createOrder(member(), item);
		assertThat(expireOrderService.expireOrder(orderId, orderPaymentDeadline.expiresAt(LocalDateTime.now())))
			.isTrue();
		OutboxEvent event = outboxPersistence.findAll().stream()
			.filter(saved -> saved.getAggregateId().equals(orderId))
			.findFirst().orElseThrow();
		return StockRestoreConsumeCommand.builder()
			.eventId(event.getEventId())
			.orderId(orderId)
			.items(List.of(StockRestoreConsumeCommand.Item.builder()
				.productId(item.getProductId())
				.quantity(item.getQuantity())
				.build()))
			.build();
	}

	private static OrderCreateItem item(Long productId, int quantity) {
		return OrderCreateItem.builder().productId(productId).quantity(quantity).build();
	}

	private Long member() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("order-stock-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u" + suffix))).getId();
	}

	private Long product(int stockQuantity) {
		Long productId = productPersistence.save(Product.create(
			"order-stock-" + UUID.randomUUID(), UNIT_PRICE, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, stockQuantity));
		return productId;
	}
}
