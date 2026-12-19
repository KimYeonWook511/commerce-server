package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.common.exception.CustomException;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.GetPaymentUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 결제 시작에 요청이 겹칠 때 진 요청이 처음부터 다시 판정해 계약의 답을 받는지 실제 DB 위에서 확인한다.
 * 유일 제약과 낙관 락이 이 방어의 전부라 대역으로는 거동이 재현되지 않는다.
 *
 * <p>경우마다 두 순서를 만든다. 진 쪽이 판정에 쓸 행을 다 읽고 첫 쓰기 직전에 멈춘 사이 이긴 쪽이 커밋하는
 * 순서와, 이긴 쪽이 커밋한 뒤에 진 쪽이 읽는 순서다. 멈추는 장치는 순서만 정하고 저장은 진짜 메서드가 한다.
 *
 * <p>주문 만료와는 막는 장치가 없어 겹치면 취소된 주문에 결제 대기가 남는다. 그 뒤의 응답과 조회가 그 시도를
 * 어떻게 보이는지도 여기서 본다.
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
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class StartPaymentUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final int THREADS = 2;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private PaymentApprovalService paymentApprovalService;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private OrderQueryService orderQueryService;

	/** 결제할 수 없는 주문의 승인 요청이 결제사를 부르지 않는지 보려고 바꾼다 */
	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	/** 진 쪽의 첫 쓰기 직전에 세우려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, memberPersistence, productPersistence, orderPersistence, outboxPersistence
		);
	}

	// ── 같은 키 ─────────────────────────────────────────────────

	@DisplayName("같은 키의 결제 시작이 이긴 쪽 커밋 전에 판정을 마쳤어도 다시 판정해 같은 결제 번호를 받는다")
	@Test
	void start_whenSameKeyLoserReadBeforeWinnerCommit_returnsWinnersAttempt() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);

		Race race = raceWithLoserReadingFirst(
			() -> start(member, order, "same-key"),
			() -> start(member, order, "same-key"));

		assertSameKeyOutcome(race, order);
	}

	@DisplayName("같은 키의 결제 시작이 이긴 쪽 커밋 뒤에 오면 같은 결제 번호를 받는다")
	@Test
	void start_whenSameKeyLoserReadAfterWinnerCommit_returnsWinnersAttempt() {
		Member member = saveMember();
		Order order = saveOrder(member);

		Race race = raceWithWinnerCommittingFirst(
			() -> start(member, order, "same-key"),
			() -> start(member, order, "same-key"));

		assertSameKeyOutcome(race, order);
	}

	@DisplayName("결제 대기가 있는 주문에 같은 새 키가 이긴 쪽 커밋 전에 판정을 마쳤어도 같은 결제 번호를 받고 그 시도는 중단되지 않는다")
	@Test
	void start_whenSameNewKeyOverReadyLoserReadBeforeWinnerCommit_keepsNewAttempt() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);
		PaymentView previous = start(member, order, "first-key");

		Race race = raceWithLoserReadingFirst(
			() -> start(member, order, "second-key"),
			() -> start(member, order, "second-key"));

		assertSameNewKeyOverReadyOutcome(race, order, previous);
	}

	@DisplayName("결제 대기가 있는 주문에 같은 새 키가 이긴 쪽 커밋 뒤에 오면 같은 결제 번호를 받고 그 시도는 중단되지 않는다")
	@Test
	void start_whenSameNewKeyOverReadyLoserReadAfterWinnerCommit_keepsNewAttempt() {
		Member member = saveMember();
		Order order = saveOrder(member);
		PaymentView previous = start(member, order, "first-key");

		Race race = raceWithWinnerCommittingFirst(
			() -> start(member, order, "second-key"),
			() -> start(member, order, "second-key"));

		assertSameNewKeyOverReadyOutcome(race, order, previous);
	}

	@DisplayName("같은 회원이 여러 번 같은 키로 동시에 결제 시작을 보내도 모두 같은 결제 번호를 받는다")
	@Test
	void start_whenSameKeyRacesFreely_returnsSingleAttemptToAll() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);

		Outcome outcome = runConcurrently(index -> start(member, order, "same-key"));

		assertThat(outcome.unexpected).isEmpty();
		assertThat(outcome.rejections).isEmpty();
		assertThat(outcome.successes).hasSize(THREADS);
		assertThat(outcome.successes.stream().map(PaymentView::paymentNumber).distinct()).hasSize(1);
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	// ── 다른 키, 같은 주문 ───────────────────────────────────────

	@DisplayName("같은 주문에 다른 키가 이긴 쪽 커밋 전에 판정을 마쳤으면 다시 판정해 이긴 시도를 끝내고 새 시도를 만든다")
	@Test
	void start_whenDifferentKeyLoserReadBeforeWinnerCommit_supersedesWinner() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);

		Race race = raceWithLoserReadingFirst(
			() -> start(member, order, "winner-key"),
			() -> start(member, order, "loser-key"));

		assertDifferentKeyOutcome(race, order);
	}

	@DisplayName("같은 주문에 다른 키가 이긴 쪽 커밋 뒤에 오면 이긴 시도를 끝내고 새 시도를 만든다")
	@Test
	void start_whenDifferentKeyLoserReadAfterWinnerCommit_supersedesWinner() {
		Member member = saveMember();
		Order order = saveOrder(member);

		Race race = raceWithWinnerCommittingFirst(
			() -> start(member, order, "winner-key"),
			() -> start(member, order, "loser-key"));

		assertDifferentKeyOutcome(race, order);
	}

	@DisplayName("같은 주문에 결제 시작이 서로 다른 키로 동시에 들어와도 활성 시도는 하나뿐이다")
	@Test
	void start_whenDifferentKeysRaceFreely_leavesOneActivePayment() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);

		Outcome outcome = runConcurrently(index -> start(member, order, "race-key-" + index));

		assertThat(outcome.unexpected).isEmpty();
		assertThat(outcome.rejections).isEmpty();
		assertThat(outcome.successes).hasSize(THREADS);
		assertThat(activeCount()).isEqualTo(1);
		assertThat(outcome.successes)
			.extracting(view -> getPaymentUseCase.get(member.getId(), view.paymentNumber()).status())
			.filteredOn(status -> status == VisibleState.Status.EXPIRED)
			.hasSize(THREADS - 1);
	}

	// ── 같은 키, 다른 주문 ───────────────────────────────────────

	@DisplayName("같은 키로 다른 주문이 이긴 쪽 커밋 전에 판정을 마쳤으면 키 충돌을 받고 자기 주문의 결제 대기는 그대로다")
	@Test
	void start_whenSameKeyOtherOrderLoserReadBeforeWinnerCommit_rejectsAndKeepsReady() throws InterruptedException {
		Member member = saveMember();
		// 한 회원의 결제할 수 있는 주문 둘은 마이그레이션 전에 만든 결제 전 주문이 남았을 때만 생긴다.
		Order loserOrder = saveOrder(member);
		PaymentView loserReady = start(member, loserOrder, "loser-order-first");
		orderPersistence.leaveAsOlderInitOrderOfMigration(loserOrder.getId());
		Order winnerOrder = saveOrder(member);

		Race race = raceWithLoserReadingFirst(
			() -> start(member, winnerOrder, "shared-key"),
			() -> start(member, loserOrder, "shared-key"));

		assertSameKeyOtherOrderOutcome(race, winnerOrder, loserOrder, loserReady);
	}

	@DisplayName("같은 키로 다른 주문이 이긴 쪽 커밋 뒤에 오면 키 충돌을 받고 자기 주문의 결제 대기는 그대로다")
	@Test
	void start_whenSameKeyOtherOrderLoserReadAfterWinnerCommit_rejectsAndKeepsReady() {
		Member member = saveMember();
		// 한 회원의 결제할 수 있는 주문 둘은 마이그레이션 전에 만든 결제 전 주문이 남았을 때만 생긴다.
		Order loserOrder = saveOrder(member);
		PaymentView loserReady = start(member, loserOrder, "loser-order-first");
		orderPersistence.leaveAsOlderInitOrderOfMigration(loserOrder.getId());
		Order winnerOrder = saveOrder(member);

		Race race = raceWithWinnerCommittingFirst(
			() -> start(member, winnerOrder, "shared-key"),
			() -> start(member, loserOrder, "shared-key"));

		assertSameKeyOtherOrderOutcome(race, winnerOrder, loserOrder, loserReady);
	}

	// ── 승인 확정 ────────────────────────────────────────────────

	@DisplayName("결제 시작이 판정을 마친 뒤 승인 확정이 앞 시도를 먼저 완료로 바꾸면 이미 결제된 주문이라는 거부를 받는다")
	@Test
	void start_whenApprovalCompletesAfterStartRead_rejectsWithAlreadyPaid() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment previous = paymentPersistence.findByPaymentNumber(
			start(member, order, "first-key").paymentNumber()).orElseThrow();

		Race race = raceWithLoserReadingFirst(
			() -> completeApproval(previous, order),
			() -> start(member, order, "second-key"));

		assertAlreadyPaidOutcome(race, order, previous);
	}

	@DisplayName("승인 확정이 앞 시도를 완료로 바꾼 뒤에 온 결제 시작은 이미 결제된 주문이라는 거부를 받는다")
	@Test
	void start_whenApprovalCompletedBeforeStartRead_rejectsWithAlreadyPaid() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment previous = paymentPersistence.findByPaymentNumber(
			start(member, order, "first-key").paymentNumber()).orElseThrow();

		Race race = raceWithWinnerCommittingFirst(
			() -> completeApproval(previous, order),
			() -> start(member, order, "second-key"));

		assertAlreadyPaidOutcome(race, order, previous);
	}

	@DisplayName("승인을 호출하고 응답을 기다리는 결제가 있으면 새 결제 요청이 겹쳐 와도 그 행이 자리를 지킨다")
	@Test
	void start_whenApprovalInFlight_keepsSlotAndRejectsNewAttempts() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment inFlight = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-in-flight", "idem-in-flight", order.getTotalPrice());
		inFlight.markInProgress("pg-payment-1", LocalDateTime.now());
		paymentPersistence.save(inFlight);

		Outcome outcome = runConcurrently(index -> start(member, order, "in-flight-key-" + index));

		assertThat(outcome.successes).isEmpty();
		assertThat(outcome.unexpected).isEmpty();
		assertThat(outcome.rejections).hasSize(THREADS)
			.allSatisfy(ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_RESULT_PENDING));

		// 진행 중인 승인이 슬롯을 반납하면 그 승인이 성공했을 때 한 주문에 승인이 둘 성립한다.
		Payment kept = paymentPersistence.findById(inFlight.getId()).orElseThrow();
		assertThat(kept.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(kept.getActiveOrderKey()).isEqualTo(order.getId());
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	// ── 주문 만료 ────────────────────────────────────────────────

	@DisplayName("결제 시작과 주문 만료가 겹쳐 취소된 주문에 결제 대기가 남으면 그 뒤로는 결제 조회에서 중단으로 보이고 주문 내역에는 보이지 않으며 승인 요청은 결제할 수 없는 주문이라는 거부를 받는다")
	@Test
	void start_whenOrderExpiresBeforeAttemptIsSaved_leavesReadyShownAsExpired() throws InterruptedException {
		Member member = saveMember();
		Order order = saveOrder(member);

		Race race = raceWithLoserReadingFirst(
			() -> {
				expireOrderService.expireOrder(order.getId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()));
				return null;
			},
			() -> start(member, order, "expiring-key"));

		// 겹친 결제 시작은 취소 전에 주문을 읽어 판정했으므로 결제 대기를 받는다.
		PaymentView overlapped = race.loserResult(PaymentView.class);
		assertThat(overlapped.status()).isEqualTo(VisibleState.Status.READY);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(paymentPersistence.findByPaymentNumber(overlapped.paymentNumber()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.READY);

		PaymentView replayed = start(member, order, "expiring-key");
		assertThat(replayed.paymentNumber()).isEqualTo(overlapped.paymentNumber());
		assertThat(replayed.status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThatThrownBy(() -> approvePaymentUseCase.approve(
			member.getId(), overlapped.paymentNumber(), "pg-payment-expiring", UNIT_PRICE))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_PAYABLE));
		then(paymentGatewayPort).shouldHaveNoInteractions();
		assertThat(getPaymentUseCase.get(member.getId(), overlapped.paymentNumber()).status())
			.isEqualTo(VisibleState.Status.EXPIRED);
		// 결제 대기만 남은 주문이라 주문 내역에는 보이지 않는다.
		assertThat(orderQueryService.getMyOrders(member.getId(), null, 20).orders()).isEmpty();
		assertThatThrownBy(() -> orderQueryService.getMyOrder(member.getId(), order.getId()))
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
	}

	// ── 단언 ─────────────────────────────────────────────────────

	private void assertSameKeyOutcome(Race race, Order order) {
		PaymentView winner = (PaymentView) race.winnerResult();
		PaymentView loser = race.loserResult(PaymentView.class);

		assertThat(loser.paymentNumber()).isEqualTo(winner.paymentNumber());
		assertThat(paymentPersistence.count()).isEqualTo(1);
		Payment payment = paymentPersistence.findByPaymentNumber(winner.paymentNumber()).orElseThrow();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(payment.getActiveOrderKey()).isEqualTo(order.getId());
	}

	private void assertSameNewKeyOverReadyOutcome(Race race, Order order, PaymentView previous) {
		PaymentView winner = (PaymentView) race.winnerResult();
		PaymentView loser = race.loserResult(PaymentView.class);

		assertThat(loser.paymentNumber()).isEqualTo(winner.paymentNumber());
		assertThat(paymentPersistence.count()).isEqualTo(2);
		Payment current = paymentPersistence.findByPaymentNumber(winner.paymentNumber()).orElseThrow();
		assertThat(current.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(current.getActiveOrderKey()).isEqualTo(order.getId());
		Payment superseded = paymentPersistence.findByPaymentNumber(previous.paymentNumber()).orElseThrow();
		assertThat(superseded.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(superseded.getCloseCode()).isEqualTo(PaymentCloseCode.SUPERSEDED);
	}

	private void assertDifferentKeyOutcome(Race race, Order order) {
		PaymentView winner = (PaymentView) race.winnerResult();
		PaymentView loser = race.loserResult(PaymentView.class);

		assertThat(loser.paymentNumber()).isNotEqualTo(winner.paymentNumber());
		assertThat(activeCount()).isEqualTo(1);
		assertThat(paymentPersistence.findActiveByOrderId(order.getId()).orElseThrow().getPaymentNumber())
			.isEqualTo(loser.paymentNumber());
		Payment superseded = paymentPersistence.findByPaymentNumber(winner.paymentNumber()).orElseThrow();
		assertThat(superseded.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(superseded.getCloseCode()).isEqualTo(PaymentCloseCode.SUPERSEDED);
	}

	private void assertSameKeyOtherOrderOutcome(
		Race race,
		Order winnerOrder,
		Order loserOrder,
		PaymentView loserReady
	) {
		PaymentView winner = (PaymentView) race.winnerResult();
		assertThat(race.loserThrown())
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_IDEMPOTENCY_KEY_CONFLICT));

		assertThat(paymentPersistence.findByPaymentNumber(winner.paymentNumber()).orElseThrow().getOrderId())
			.isEqualTo(winnerOrder.getId());
		Payment kept = paymentPersistence.findByPaymentNumber(loserReady.paymentNumber()).orElseThrow();
		assertThat(kept.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(kept.getActiveOrderKey()).isEqualTo(loserOrder.getId());
		assertThat(paymentPersistence.count()).isEqualTo(2);
	}

	private void assertAlreadyPaidOutcome(Race race, Order order, Payment previous) {
		assertThat(race.loserThrown())
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_ALREADY_PAID));

		Payment completed = paymentPersistence.findById(previous.getId()).orElseThrow();
		assertThat(completed.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(completed.getActiveOrderKey()).isEqualTo(order.getId());
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.PAID);
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	// ── 순서 만들기 ──────────────────────────────────────────────

	/**
	 * 진 쪽을 판정에 쓸 행을 다 읽고 첫 쓰기 직전에 세운 채 이긴 쪽을 끝까지 커밋시키고, 그다음 진 쪽을
	 * 풀어 준다.
	 */
	private Race raceWithLoserReadingFirst(Supplier<?> winnerCall, Supplier<?> loserCall)
		throws InterruptedException {
		Gate gate = new Gate();
		willAnswer(gate::pauseLoserBeforeFirstWrite).given(paymentRepository).save(any());
		willAnswer(gate::pauseLoserBeforeFirstWrite).given(paymentRepository).saveChecked(any());

		AtomicReference<Object> loserResult = new AtomicReference<>();
		AtomicReference<Throwable> loserThrown = new AtomicReference<>();
		Thread loser = new Thread(() -> {
			try {
				loserResult.set(loserCall.get());
			} catch (Throwable ex) {
				loserThrown.set(ex);
			}
		});
		gate.loser = loser;
		loser.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		Object winnerResult = winnerCall.get();
		gate.release.countDown();
		loser.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		assertThat(gate.releasedBySignal).isTrue();
		return new Race(winnerResult, loserResult.get(), loserThrown.get());
	}

	private Race raceWithWinnerCommittingFirst(Supplier<?> winnerCall, Supplier<?> loserCall) {
		Object winnerResult = winnerCall.get();
		try {
			return new Race(winnerResult, loserCall.get(), null);
		} catch (RuntimeException ex) {
			return new Race(winnerResult, null, ex);
		}
	}

	private Payment completeApproval(Payment payment, Order order) {
		paymentService.markInProgress(payment.getId(), "pg-payment-1", LocalDateTime.now());
		paymentApprovalService.complete(payment.getId(), order.getId(), approvalOf(payment, order.getTotalPrice(), "pg-tx-1"));
		return payment;
	}

	private Outcome runConcurrently(RequestSender sender) throws InterruptedException {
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
					outcome.successes.add(sender.send(index));
				} catch (CustomException ex) {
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

	private long activeCount() {
		return paymentPersistence.findAll().stream()
			.filter(payment -> payment.getActiveOrderKey() != null)
			.count();
	}

	private PaymentView start(Member member, Order order, String idempotencyKey) {
		return startPaymentUseCase.start(
			new StartPaymentCommand(member.getId(), order.getId(), PaymentPg.TOSSPAYMENTS, idempotencyKey));
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("start-payment-race-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("race-user")));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		return orderPersistence.saveAndFlush(order);
	}

	/** 진 쪽 스레드의 첫 결제 쓰기 직전에만 선다. 이긴 쪽과 그 뒤의 다시 판정은 지나간다 */
	private static final class Gate {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final AtomicBoolean releasedBySignal = new AtomicBoolean(false);
		private volatile Thread loser;

		private Object pauseLoserBeforeFirstWrite(InvocationOnMock invocation) throws Throwable {
			if (Thread.currentThread() == loser && reached.getCount() > 0) {
				reached.countDown();
				releasedBySignal.set(release.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return invocation.callRealMethod();
		}
	}

	private record Race(Object winnerResult, Object loserResult, Throwable loserThrown) {

		private <T> T loserResult(Class<T> type) {
			assertThat(loserThrown).isNull();
			return type.cast(loserResult);
		}
	}

	@FunctionalInterface
	private interface RequestSender {
		PaymentView send(int index);
	}

	private static class Outcome {
		private final List<PaymentView> successes = new CopyOnWriteArrayList<>();
		private final ConcurrentLinkedQueue<CustomException> rejections = new ConcurrentLinkedQueue<>();
		private final ConcurrentLinkedQueue<Exception> unexpected = new ConcurrentLinkedQueue<>();
	}
}
