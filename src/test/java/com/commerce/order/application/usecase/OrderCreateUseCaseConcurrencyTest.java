package com.commerce.order.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;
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

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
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
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class, ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class, OrderPersistenceTestSupport.class, PaymentPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class})
class OrderCreateUseCaseConcurrencyTest {

	/** 순서를 강제할 주문 생성을 이 이름의 스레드로 돌려, 대역이 그 주문 생성만 세워 두게 한다 */
	private static final String PAUSED_CREATION = "order-create-paused-creation";

	private static final long WAIT_SECONDS = 10;

	/** 주문 생성이 옛 주문의 결제 시도를 읽은 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private PendingPaymentReader pendingPaymentReader;

	/** 주문 생성이 옛 주문의 주문 행을 잠근 채 자리를 비운 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private OrderRepository orderRepository;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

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
			memberPersistence, productPersistence, stockPersistence, orderPersistence, paymentPersistence,
			outboxPersistence
		);
	}

	@DisplayName("같은 키·같은 내용을 동시에 여러 번 보내면 모두 같은 주문을 받고, 재고가 주문 수량만큼만 있어도 재고 부족이 없다")
	@Test
	void createOrder_whenSameKeySentConcurrently_allReceiveSameOrder() throws InterruptedException {
		// given
		int threadCount = 5;
		Long memberId = newMemberId();
		Product product = productPersistence.save(createProduct("concurrent-same-key", 5000));
		stockPersistence.save(createStock(product, 2));
		OrderCreateCommand command = command(memberId, "same-key", List.of(product.getId()), 2, 10_000);

		// when
		List<Object> outcomes = runConcurrently(Collections.nCopies(threadCount, command));

		// then
		assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome).isInstanceOf(OrderCreateResult.class));
		assertThat(outcomes.stream().map(outcome -> ((OrderCreateResult)outcome).getOrderId()).distinct()).hasSize(1);
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isZero();
	}

	@DisplayName("한 회원이 서로 다른 키로 동시에 보내면 하나만 만들어지고 나머지는 진행 중인 주문 거부이며 재고는 한 주문만큼 준다")
	@Test
	void createOrder_whenOneMemberSendsDifferentKeysConcurrently_createsOneAndRejectsOthers()
		throws InterruptedException {
		// given
		int threadCount = 5;
		Long memberId = newMemberId();
		Product product = productPersistence.save(createProduct("concurrent-different-keys", 1000));
		stockPersistence.save(createStock(product, 10));
		List<OrderCreateCommand> commands = new ArrayList<>();
		for (int i = 0; i < threadCount; i++) {
			commands.add(command(memberId, "key-" + i, List.of(product.getId()), 2, 2000));
		}

		// when
		List<Object> outcomes = runConcurrently(commands);

		// then
		List<Object> created = outcomes.stream().filter(OrderCreateResult.class::isInstance).toList();
		assertThat(created).hasSize(1);
		assertThat(outcomes).filteredOn(outcome -> !(outcome instanceof OrderCreateResult))
			.hasSize(threadCount - 1)
			.allSatisfy(outcome -> assertInProgress(outcome));
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(orderPersistence.findInProgressOrderId(memberId))
			.contains(((OrderCreateResult)created.getFirst()).getOrderId());
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isEqualTo(8);
	}

	@DisplayName("만료 시점이 지난 옛 주문이 있는 회원이 서로 다른 키로 동시에 보내도 옛 주문은 한 번만 만료되고 새 주문은 하나만 만들어진다")
	@Test
	void createOrder_whenMemberWithExpiredOrderSendsConcurrently_expiresOnceAndCreatesOne()
		throws InterruptedException {
		// given
		int threadCount = 4;
		Long memberId = newMemberId();
		Product product = productPersistence.save(createProduct("concurrent-expired-previous", 1000));
		stockPersistence.save(createStock(product, 10));
		Long previousOrderId = ((OrderCreateResult)runConcurrently(
			List.of(command(memberId, "previous", List.of(product.getId()), 1, 1000))).getFirst()).getOrderId();
		orderPersistence.moveCreatedAt(previousOrderId,
			orderPaymentDeadline.latestExpiredCreatedAt(LocalDateTime.now()));
		List<OrderCreateCommand> commands = new ArrayList<>();
		for (int i = 0; i < threadCount; i++) {
			commands.add(command(memberId, "next-" + i, List.of(product.getId()), 1, 1000));
		}

		// when
		List<Object> outcomes = runConcurrently(commands);

		// then
		assertThat(outcomes).filteredOn(OrderCreateResult.class::isInstance).hasSize(1);
		assertThat(outcomes).filteredOn(outcome -> !(outcome instanceof OrderCreateResult))
			.hasSize(threadCount - 1)
			.allSatisfy(outcome -> assertInProgress(outcome));
		assertThat(orderPersistence.getOrderStatusById(previousOrderId)).isEqualTo(OrderStatus.CANCELED);
		assertThat(outboxPersistence.count()).isEqualTo(1);
		assertThat(orderPersistence.count()).isEqualTo(2);
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isEqualTo(8);
	}

	@DisplayName("다른 회원의 주문에 묶일 키로 두 회원이 동시에 보내도 각자 자기 주문을 받는다")
	@Test
	void createOrder_whenTwoMembersSendSameKeyConcurrently_eachReceivesOwnOrder() throws InterruptedException {
		// given
		Product product = productPersistence.save(createProduct("concurrent-shared-key", 1000));
		stockPersistence.save(createStock(product, 10));
		Long first = newMemberId();
		Long second = newMemberId();

		// when
		List<Object> outcomes = runConcurrently(List.of(
			command(first, "shared-key", List.of(product.getId()), 1, 1000),
			command(second, "shared-key", List.of(product.getId()), 1, 1000)));

		// then
		assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome).isInstanceOf(OrderCreateResult.class));
		assertThat(orderPersistence.findInProgressOrderId(first))
			.contains(((OrderCreateResult)outcomes.get(0)).getOrderId());
		assertThat(orderPersistence.findInProgressOrderId(second))
			.contains(((OrderCreateResult)outcomes.get(1)).getOrderId());
		assertThat(stockPersistence.findByProductId(product.getId()).orElseThrow().getQuantity()).isEqualTo(8);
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
		assertThat(errors).hasSize(1).allSatisfy(error -> assertInProgress(error));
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

	// ── 만료 시점이 지난 옛 주문의 승인 요청과 새 주문 생성의 겹침 ──

	@DisplayName("주문 생성이 옛 주문의 결제 시도를 읽은 뒤 승인 직전 쓰기가 먼저 커밋하면, 옛 시도는 확인 중이고 다시 판정한 주문 생성은 진행 중인 주문 거부다")
	@Test
	void createOrder_whenApprovalCommitsAfterCreationReadPayment_rejectsAsInProgress() throws InterruptedException {
		// given
		PreviousOrder previous = previousOrderWithReadyPayment();
		Pause pause = new Pause();
		willAnswer(pause::callRealThenWait).given(pendingPaymentReader).findPendingPaymentNumbers(any());

		// when
		Paused creation = createWhilePaused(pause, previous, () ->
			paymentService.markInProgress(previous.payment().getId(), "pk-" + previous.payment().getId(),
				previous.approvalRequestedAt()));

		// then
		creation.assertResumed();
		assertInProgress(creation.outcome.get());
		verify(pendingPaymentReader, atLeast(2)).findPendingPaymentNumbers(any());
		assertThat(orderPersistence.getOrderStatusById(previous.orderId())).isEqualTo(OrderStatus.INIT);
		assertThat(orderPersistence.findInProgressOrderId(previous.memberId())).contains(previous.orderId());
		assertThat(paymentPersistence.findById(previous.payment().getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(orderPersistence.count()).isEqualTo(1);
		assertThat(outboxPersistence.count()).isZero();
	}

	@DisplayName("주문 생성이 옛 주문 행을 잠그고 만료한 뒤 승인 직전 쓰기가 오면, 그 커밋을 기다려 취소를 보고 결제할 수 없다고 거부해 결제사를 부르지 않는다")
	@Test
	void createOrder_whenCreationLocksPreviousOrderFirst_approvalRejectedAsNotPayable() throws Exception {
		// given
		PreviousOrder previous = previousOrderWithReadyPayment();
		Pause pause = new Pause();
		willAnswer(pause::callRealThenWait).given(orderRepository).saveChecked(any(Order.class));
		AtomicReference<Throwable> approvalFailure = new AtomicReference<>();

		// when
		Paused creation = createWhilePaused(pause, previous, () -> {
			Thread approval = new Thread(() -> {
				try {
					paymentService.markInProgress(previous.payment().getId(), "pk-" + previous.payment().getId(),
						previous.approvalRequestedAt());
				} catch (Throwable ex) {
					approvalFailure.set(ex);
				}
			});
			approval.start();
			// 승인 직전 쓰기가 주문 행 잠금을 기다리게 둔다. 늦게 닿아도 결과는 같다.
			sleep(300);
			return approval;
		});

		// then
		creation.assertResumed();
		Thread approval = creation.counterpart.get();
		approval.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertThat(approvalFailure.get()).isInstanceOfSatisfying(PaymentException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_PAYABLE));
		assertThat(creation.outcome.get()).isInstanceOf(OrderCreateResult.class);
		Long newOrderId = ((OrderCreateResult)creation.outcome.get()).getOrderId();
		assertThat(orderPersistence.findInProgressOrderId(previous.memberId())).contains(newOrderId);
		assertThat(orderPersistence.getOrderStatusById(previous.orderId())).isEqualTo(OrderStatus.CANCELED);
		Payment closed = paymentPersistence.findById(previous.payment().getId()).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		assertThat(closed.getPgPaymentKey()).isNull();
		assertThat(outboxPersistence.count()).isEqualTo(1);
	}

	/** 만료 시점이 1분 지난 결제 전 주문과 그 결제 대기 시도. 승인 요청 시각은 만료 시점 직전이다 */
	private PreviousOrder previousOrderWithReadyPayment() throws InterruptedException {
		Long memberId = newMemberId();
		Product product = productPersistence.save(createProduct("previous-" + UUID.randomUUID(), 1000));
		stockPersistence.save(createStock(product, 10));
		OrderCreateResult created = (OrderCreateResult)runConcurrently(
			List.of(command(memberId, "previous", List.of(product.getId()), 1, 1000))).getFirst();
		LocalDateTime createdAt = orderPaymentDeadline.latestExpiredCreatedAt(LocalDateTime.now().minusMinutes(1));
		orderPersistence.moveCreatedAt(created.getOrderId(), createdAt);
		Payment payment = paymentPersistence.save(Payment.start(created.getOrderId(), memberId, PaymentPg.TOSSPAYMENTS,
			"PAY-" + UUID.randomUUID(), "pay-" + UUID.randomUUID(), 1000));
		return new PreviousOrder(memberId, product.getId(), created.getOrderId(), payment,
			orderPaymentDeadline.expiresAt(createdAt).minusSeconds(1));
	}

	private record PreviousOrder(Long memberId, Long productId, Long orderId, Payment payment,
		LocalDateTime approvalRequestedAt) {
	}

	/**
	 * 같은 회원의 새 주문 생성을 세워 둔 채 상대를 돌리고, 주문 생성을 마저 진행시킨다. 상대가 끝난 뒤에야 주문
	 * 생성이 이어진다.
	 */
	private <T> Paused createWhilePaused(Pause pause, PreviousOrder previous, Supplier<T> counterpart)
		throws InterruptedException {
		Paused paused = new Paused();
		Thread thread = new Thread(() -> {
			try {
				paused.outcome.set(createOrderUseCase.createOrder(
					command(previous.memberId(), "next", List.of(previous.productId()), 1, 1000)));
			} catch (Throwable ex) {
				paused.outcome.set(ex);
			}
		}, PAUSED_CREATION);
		thread.start();

		assertThat(pause.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		T result = counterpart.get();
		if (result instanceof Thread counterpartThread) {
			paused.counterpart.set(counterpartThread);
		}
		pause.resume.countDown();
		thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS * 2));
		paused.resumed.set(pause.resumedBySignal.get());
		return paused;
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static final class Pause {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch resume = new CountDownLatch(1);
		/** 창이 실제로 열렸는지. 세워 둔 주문 생성이 신호를 못 받고 그냥 지나가면 경합이 서지 않는다 */
		private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);

		private Object callRealThenWait(InvocationOnMock invocation) throws Throwable {
			Object result = invocation.callRealMethod();
			if (PAUSED_CREATION.equals(Thread.currentThread().getName()) && reached.getCount() > 0) {
				reached.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		}
	}

	private static final class Paused {

		private final AtomicReference<Object> outcome = new AtomicReference<>();
		private final AtomicReference<Thread> counterpart = new AtomicReference<>();
		private final AtomicBoolean resumed = new AtomicBoolean(false);

		private void assertResumed() {
			assertThat(resumed).isTrue();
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

	private static void assertInProgress(Object outcome) {
		assertThat(outcome).isInstanceOfSatisfying(OrderException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_IN_PROGRESS));
	}

	private OrderCreateCommand command(Long memberId, List<Long> productIds, int quantity, long expectedAmount) {
		return command(memberId, UUID.randomUUID().toString(), productIds, quantity, expectedAmount);
	}

	private OrderCreateCommand command(Long memberId, String idempotencyKey, List<Long> productIds, int quantity,
		long expectedAmount) {
		return OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey(idempotencyKey)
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
