package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.approveError;
import static com.commerce.payment.application.port.FakePaymentGateway.approved;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupAwaitingApproval;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotApprovable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.usecase.NotifyPaymentUseCase;
import com.commerce.payment.application.usecase.ReconcilePaymentUseCase;
import com.commerce.payment.application.usecase.ResolveLookupUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.ReconcileTarget;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 후처리 주기 둘이 같은 결제를 동시에 집을 때의 불변식을 확인한다. 집는 자리의 낙관 락과 통지 시각을
 * 남기는 순서가 이 방어의 전부라 실제 DB 위에서만 거동이 재현된다.
 *
 * <p>대사와 통지를 한 클래스에 둔다. 둘 다 같은 진입점이 깨우는 주기이고 겹쳤을 때 무엇을 지켜야 하는지가
 * 한 쌍으로 읽혀야 한다 — 대사의 집기는 두 번 반영되지 않아야 하고, 통지는 두 번 나가더라도 유실되지 않아야 한다.
 *
 * <p>집기와 통지는 어느 쪽이 이기는지 단언하지 않는다. 승자는 타이밍에 달려 있다.
 *
 * <p>대사가 다시 보낸 승인의 답을 기다리거나 반영하는 동안 다른 흐름이 같은 시도를 끝내는 경우는, 다른 흐름이 먼저
 * 커밋한 순서와 대사가 할 일을 정한 뒤 커밋 전에 부딪히는 순서를 모두 만든다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@TestPropertySource(properties = "payment.postprocess.notify.escalation=0s")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class PaymentPostProcessConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final int THREADS = 2;
	private static final long WAIT_SECONDS = 10;
	private static final String PG_PAYMENT_KEY = "pg-payment-1";

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private NotifyPaymentUseCase notifyPaymentUseCase;

	@Autowired
	private ResolveLookupUseCase resolveLookupUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	/** 앞 회차가 집은 시도를 다시 집을 만큼 시간을 보내려고 바꿔 끼운다 */
	@MockitoBean
	private Clock clock;

	/** 대상을 고른 뒤나 답을 저장하기 직전에 세우려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	/** 승인을 확정하는 쪽을 확정 트랜잭션 직전에 세우려고 감싼다 */
	@MockitoSpyBean
	private PaymentApprovalService paymentApprovalService;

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

	private FakePaymentGateway gateway;

	/** 멈춰 둔 시각. 비어 있으면 실제 시각이 흐른다 */
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();

	private final AtomicInteger notifyCount = new AtomicInteger();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	/** 결제사는 따로 정하지 않으면 조회에 답하지 않는다. 집기와 통지만 보는 테스트는 그대로 둔다 */
	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		now.set(null);
		willAnswer(invocation -> {
			LocalDateTime fixed = now.get();
			return fixed == null ? Instant.now() : fixed.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		notifyCount.set(0);
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("대사 둘이 같은 결제를 고른 뒤 함께 집어도 집기는 한 번만 반영되고 집은 쪽만 결제사를 조회한다")
	@Test
	void reconcile_whenTwoCyclesPickTheSamePayment_picksItOnce() throws InterruptedException {
		Payment payment = unknownPayment();
		AtomicInteger selected = new AtomicInteger();
		willAnswer(invocation -> {
			Object targets = invocation.callRealMethod();
			if (List.of(new ReconcileTarget(payment.getId(), 0)).equals(targets)) {
				selected.incrementAndGet();
			}
			return targets;
		}).given(paymentRepository).findUnknownReconcileTargets(anyInt(), anyInt(), any());
		// 한 회차의 마지막 조회에서 서로 기다려, 둘 다 고른 뒤에야 집는다.
		CyclicBarrier bothSelected = new CyclicBarrier(THREADS);
		willAnswer(invocation -> {
			Object targets = invocation.callRealMethod();
			bothSelected.await(WAIT_SECONDS, TimeUnit.SECONDS);
			return targets;
		}).given(paymentRepository).findInProgressReconcileTargets(any(), anyInt(), eq(Integer.MAX_VALUE), any());

		List<Exception> unexpected = runConcurrently(() -> reconcilePaymentUseCase.reconcile());

		assertThat(unexpected).isEmpty();
		assertThat(selected.get()).isEqualTo(THREADS);
		assertThat(gateway.lookupCalls()).isEqualTo(1);
		// 진 쪽은 낙관 락에 걸리거나 달라진 회차를 보고 물러나므로 회차가 두 번 오르지 않는다.
		assertThat(paymentPersistence.findById(payment.getId()).orElseThrow().getReconcileCount()).isEqualTo(1);
	}

	@DisplayName("통지가 겹쳐 돌면 두 번 나갈 수 있고, 보내지 못한 통지가 보낸 것으로 남지 않는다")
	@Test
	void notifyStalled_whenTwoCyclesOverlap_neverMarksAnUnsentNotification() throws InterruptedException {
		Payment payment = unknownPayment();
		willAnswer(invocation -> {
			notifyCount.incrementAndGet();
			return null;
		}).given(notificationPort).notifyManualReviewRequired(any(), any(), any());

		List<Exception> unexpected = runConcurrently(() -> notifyPaymentUseCase.notifyStalled());

		assertThat(unexpected).isEmpty();
		// 시각을 먼저 찍어 하나만 통과시키면 전송이 실패했을 때 다시 대상이 되지 못한다. 중복을 택한다.
		assertThat(notifyCount.get()).isBetween(1, THREADS);
		assertThat(paymentPersistence.findById(payment.getId()).orElseThrow().getLastNotifyAt()).isNotNull();
	}

	// ── 다시 보낸 승인 ───────────────────────────────────────────

	@DisplayName("대사 둘이 같은 시도에 승인을 다시 보내도 멱등키가 같고, 어느 쪽이 먼저 커밋하든 완료 하나에 환불이 없다")
	@ParameterizedTest(name = "진 쪽이 커밋 전에 부딪히나={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenTwoCyclesResend_completesOnce(boolean collides) throws InterruptedException {
		Payment payment = unknownPayment();
		gateway.answerLookup(awaiting(payment));
		Gate gate = new Gate();
		answerApprovedAndHold(gate, collides);

		reconcileWhile(gate, () -> {
			reconcileOnceIntervalPassed(payment);
			assertThat(reload(payment).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		});

		assertThat(gateway.approvePaymentNumbers())
			.containsExactly(payment.getPaymentNumber(), payment.getPaymentNumber());
		assertStillSucceeded(payment);
	}

	@DisplayName("뒤에 다시 보낸 승인이 앞 승인을 처리 중이라는 답을 받아도, 앞 대사가 받은 승인으로 완료 하나에 환불이 없다")
	@ParameterizedTest(name = "처리 중 답이 앞 대사의 저장과 부딪히나={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenLaterResendIsAnsweredProcessing_completesOnce(boolean collides) throws InterruptedException {
		Payment payment = inProgressPayment();
		gateway.answerLookup(awaiting(payment));
		Gate beforeAnswer = new Gate();
		Gate beforeSave = new Gate();
		gateway.answerApproval((sent, amount) -> {
			if (Thread.currentThread() != beforeAnswer.held) {
				return approveError(409, "IDEMPOTENT_REQUEST_PROCESSING", false, null);
			}
			beforeAnswer.pause();
			return approved(sent.getPaymentNumber(), sent.getPgPaymentKey(), amount, PgMethod.CARD);
		});
		if (collides) {
			// 처리 중 답을 저장하기 직전에 앞 대사를 풀어, 앞 대사가 시도를 읽고 저장하기 직전까지 오면 저장한다.
			willAnswer(invocation -> {
				Payment saving = invocation.getArgument(0);
				if (saving.getStatus() == PaymentStatus.SUCCEEDED) {
					return beforeSave.pause(invocation);
				}
				if (saving.getStatus() == PaymentStatus.UNKNOWN) {
					beforeSave.held = beforeAnswer.held;
					beforeAnswer.release.countDown();
					assertThat(beforeSave.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
				}
				return invocation.callRealMethod();
			}).given(paymentRepository).saveChecked(any());
		}

		reconcileWhile(beforeAnswer, () -> {
			reconcileOnceIntervalPassed(payment);
			assertThat(reload(payment).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
			beforeSave.release.countDown();
		});

		assertThat(gateway.approvePaymentNumbers())
			.containsExactly(payment.getPaymentNumber(), payment.getPaymentNumber());
		// 부딪힌 앞 대사는 시도를 다시 읽어 한 번 더 확정한다.
		then(paymentApprovalService).should(times(collides ? 2 : 1)).complete(any(), any(), any());
		assertStillSucceeded(payment);
	}

	@DisplayName("다시 보낸 승인의 거절 답을 반영하기 전에 다른 흐름이 완료를 커밋했으면 완료 그대로다")
	@ParameterizedTest(name = "거절이 커밋 전에 부딪히나={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenCompletedBeforeDeclineReflected_keepsSucceeded(boolean collides) throws InterruptedException {
		Payment payment = unknownPayment();
		gateway.answerLookup(awaiting(payment));
		Gate gate = new Gate();
		if (collides) {
			gateway.answerApproval(declined("카드사에서 거절했습니다"));
			willAnswer(invocation -> {
				Payment saving = invocation.getArgument(0);
				return saving.getStatus() == PaymentStatus.FAILED ? gate.pause(invocation) : invocation.callRealMethod();
			}).given(paymentRepository).saveChecked(any());
		} else {
			gateway.answerApproval((sent, amount) -> {
				gate.pause();
				return declined("카드사에서 거절했습니다");
			});
		}

		reconcileWhile(gate, () -> settleByLookup(payment, PaymentStatus.SUCCEEDED, lookupApproved(
			payment.getPaymentNumber(), PG_PAYMENT_KEY, UNIT_PRICE, PgMethod.CARD, false)));

		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertStillSucceeded(payment);
	}

	@DisplayName("다시 보낸 승인의 답을 반영하기 전에 다른 흐름이 시도를 실패로 끝냈으면 받아들이지 않고 승인 금액 전부의 환불을 하나 접수한다")
	@ParameterizedTest(name = "승인이 확정 전에 부딪히나={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenFailedBeforeApprovalReflected_rejectsAndOpensOneRefund(boolean collides)
		throws InterruptedException {
		Payment payment = unknownPayment();
		gateway.answerLookup(awaiting(payment));
		Gate gate = new Gate();
		answerApprovedAndHold(gate, collides);

		reconcileWhile(gate, () -> settleByLookup(payment, PaymentStatus.FAILED,
			lookupNotApprovable(payment.getPaymentNumber(), UNIT_PRICE, "만료")));

		assertThat(reload(payment).getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(refundPersistence.findAll()).singleElement().satisfies(refund -> {
			assertThat(refund.getPaymentId()).isEqualTo(payment.getId());
			assertThat(refund.getAmount()).isEqualTo(UNIT_PRICE);
		});
		assertThat(orderPersistence.getOrderStatusById(payment.getOrderId())).isEqualTo(OrderStatus.INIT);
	}

	/** 승인 답을 주되, 대사를 그 답을 받기 전이나 받은 답으로 확정하기 직전에 세운다 */
	private void answerApprovedAndHold(Gate gate, boolean beforeConfirm) {
		if (beforeConfirm) {
			willAnswer(gate::pause).given(paymentApprovalService).complete(any(), any(), any());
			return;
		}
		gateway.answerApproval((sent, amount) -> {
			gate.pause();
			return approved(sent.getPaymentNumber(), sent.getPgPaymentKey(), amount, PgMethod.CARD);
		});
	}

	/** 앞 대사가 집은 지 10초를 막 넘긴 때에 다른 대사를 돌린다. 정확히 10초에는 다시 집지 않는다 */
	private void reconcileOnceIntervalPassed(Payment payment) {
		now.set(reload(payment).getLastReconcileAt().plusSeconds(10).plus(1, ChronoUnit.MICROS));
		reconcilePaymentUseCase.reconcile();
	}

	/** 대사가 멈춰 선 사이 다른 흐름을 끝까지 돌린 뒤 대사를 마저 돌린다 */
	private void reconcileWhile(Gate gate, Runnable other) throws InterruptedException {
		AtomicReference<Throwable> thrown = new AtomicReference<>();
		Thread held = new Thread(() -> {
			try {
				reconcilePaymentUseCase.reconcile();
			} catch (Throwable ex) {
				thrown.set(ex);
			}
		});
		gate.held = held;
		held.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		other.run();
		gate.release.countDown();
		held.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertThat(held.isAlive()).isFalse();
		assertThat(thrown.get()).isNull();
	}

	/** 다른 흐름이 결제 키로 다시 확인해 시도를 끝낸다 */
	private void settleByLookup(Payment payment, PaymentStatus expected, PgLookupResult answer) {
		gateway.answerLookup(answer);
		resolveLookupUseCase.resolve(payment.getId(), PG_PAYMENT_KEY, PgCallSource.BATCH);
		assertThat(reload(payment).getStatus()).isEqualTo(expected);
	}

	private void assertStillSucceeded(Payment payment) {
		Payment succeeded = reload(payment);
		assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(succeeded.getApprovedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(orderPersistence.getOrderStatusById(payment.getOrderId())).isEqualTo(OrderStatus.PAID);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	private static PgLookupResult awaiting(Payment payment) {
		return lookupAwaitingApproval(payment.getPaymentNumber(), UNIT_PRICE);
	}

	private Payment reload(Payment payment) {
		return paymentPersistence.findById(payment.getId()).orElseThrow();
	}

	private List<Exception> runConcurrently(Runnable action) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		List<Exception> unexpected = new CopyOnWriteArrayList<>();
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					action.run();
				} catch (Exception ex) {
					unexpected.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();
		return unexpected;
	}

	private Payment unknownPayment() {
		Payment payment = inProgressPayment();
		payment.markUnknown(false, null);
		return paymentPersistence.save(payment);
	}

	private Payment inProgressPayment() {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("postprocess-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("batch-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);

		Payment payment = Payment.start(saved.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PAY-" + uniqueSuffix, "idem-" + uniqueSuffix, saved.getTotalPrice());
		payment.markInProgress(PG_PAYMENT_KEY, LocalDateTime.now().minusMinutes(5));
		return paymentPersistence.save(payment);
	}

	/** 세울 스레드가 처음 닿을 때만 선다 */
	private static final class Gate {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private volatile Thread held;

		private void pause() {
			if (Thread.currentThread() != held || reached.getCount() == 0) {
				return;
			}
			reached.countDown();
			try {
				release.await(WAIT_SECONDS, TimeUnit.SECONDS);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}

		private Object pause(InvocationOnMock invocation) throws Throwable {
			pause();
			return invocation.callRealMethod();
		}
	}
}
