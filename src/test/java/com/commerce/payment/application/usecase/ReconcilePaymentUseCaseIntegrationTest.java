package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.approveError;
import static com.commerce.payment.application.port.FakePaymentGateway.approveNoAnswer;
import static com.commerce.payment.application.port.FakePaymentGateway.approved;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupAwaitingApproval;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotApprovable;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotFinished;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willCallRealMethod;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgCallType;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 대사가 어떤 결제를 고르고 집는지 실제 DB 위에서 확인한다. 대상 조회가 인덱스와 상태 조건 위에 서 있고,
 * 집었다는 기록이 건마다 따로 커밋된다는 것도 진짜 커밋 경계에서만 드러난다.
 *
 * <p>결제사에 닿지 못한 승인을 언제 다시 보내고 그 답이 시도·주문·환불·호출 기록에 어떻게 남는지도 여기서 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class ReconcilePaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final String PG_PAYMENT_KEY = "pg-payment-1";
	private static final String PG_TRANSACTION_ID = "hist-1";
	private static final LocalDateTime NOON = LocalDateTime.of(2026, 1, 1, 12, 0);

	/** 주기가 시작되고 결제를 집기까지 걸리는 시간 */
	private static final Duration PICK_DELAY = Duration.ofMillis(50);

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private ExpireOrderService expireOrderService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@MockitoSpyBean
	private PgCallLogService pgCallLogService;

	@Autowired
	private PaymentService paymentService;

	@Autowired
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

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	/** 결제사는 따로 정하지 않으면 조회에 답하지 않는다. 집기만 보는 테스트는 그대로 둔다 */
	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		now.set(null);
		willAnswer(invocation -> {
			LocalDateTime fixed = now.get();
			return fixed == null ? Instant.now() : instantOf(fixed);
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence
		);
	}

	// ── 대상 고르기 ──────────────────────────────────────────────

	@DisplayName("결과를 모르는 결제를 집으면 회차와 집은 시각이 커밋된다")
	@Test
	void reconcile_whenPaymentIsUnknown_commitsThePickRecord() {
		Fixture fixture = unknownPayment();

		reconcilePaymentUseCase.reconcile();

		Payment payment = reload(fixture);
		assertThat(payment.getReconcileCount()).isEqualTo(1);
		assertThat(payment.getLastReconcileAt()).isNotNull();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("승인을 요청한 지 30초가 안 됐어도 결과를 모르게 된 결제는 바로 집는다")
	@Test
	void reconcile_whenJustBecameUnknown_picksWithoutWaiting() {
		now.set(NOON);
		Fixture fixture = unknownPayment(NOON.minusSeconds(13));

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(fixture).getReconcileCount()).isEqualTo(1);
		assertThat(reload(fixture).getLastReconcileAt()).isEqualTo(NOON);
	}

	@DisplayName("승인을 부르고 답을 기다리는 결제는 승인 요청부터 30초가 지나야 집는다")
	@Test
	void reconcile_whenApprovalCallIsStillInFlight_waitsThirtySeconds() {
		Fixture fixture = readyPayment();
		Payment calling = fixture.payment();
		calling.markInProgress(PG_PAYMENT_KEY, NOON);
		paymentPersistence.save(calling);

		now.set(NOON.plusSeconds(30));
		reconcilePaymentUseCase.reconcile();
		// 요청 흐름이 아직 그 호출을 쥐고 있을 수 있다.
		assertThat(reload(fixture).getReconcileCount()).isZero();

		now.set(NOON.plusSeconds(30).plus(1, ChronoUnit.MICROS));
		reconcilePaymentUseCase.reconcile();
		assertThat(reload(fixture).getReconcileCount()).isEqualTo(1);
	}

	@DisplayName("결과를 모르는 결제는 집은 횟수마다 정해진 간격이 지나야 다시 집는다")
	@ParameterizedTest(name = "집은 횟수 {0} → {1}초")
	@CsvSource({"1,10", "2,30", "3,120", "4,300", "5,600", "9,600"})
	void reconcile_whenPickedBefore_waitsThatInterval(int reconcileCount, long seconds) {
		Fixture fixture = unknownPayment(NOON.minusMinutes(5));
		Payment picked = fixture.payment();
		for (int round = 0; round < reconcileCount; round++) {
			picked.recordReconciled(round, NOON);
		}
		paymentPersistence.save(picked);

		now.set(NOON.plusSeconds(seconds));
		reconcilePaymentUseCase.reconcile();
		assertThat(reload(fixture).getReconcileCount()).isEqualTo(reconcileCount);

		now.set(NOON.plusSeconds(seconds).plus(1, ChronoUnit.MICROS));
		reconcilePaymentUseCase.reconcile();
		assertThat(reload(fixture).getReconcileCount()).isEqualTo(reconcileCount + 1);
	}

	@DisplayName("결제사가 답하지 않는 결제는 10초마다 도는 대사에서 간격이 지난 첫 주기에만 다시 집힌다")
	@Test
	void reconcile_whenNeverAnswered_picksOnlyInCyclesPastInterval() {
		Fixture fixture = unknownPayment(NOON.minusSeconds(13));
		LocalDateTime lastCycle = NOON.plusMinutes(18).plusSeconds(30);

		List<LocalDateTime> pickedCycles = new ArrayList<>();
		for (LocalDateTime cycle = NOON; !cycle.isAfter(lastCycle); cycle = cycle.plusSeconds(10)) {
			reconcileCycle(cycle);
			if (reload(fixture).getReconcileCount() > pickedCycles.size()) {
				pickedCycles.add(cycle);
			}
		}

		assertThat(pickedCycles).containsExactly(
			NOON,
			NOON.plusSeconds(20),
			NOON.plusMinutes(1),
			NOON.plusMinutes(3).plusSeconds(10),
			NOON.plusMinutes(8).plusSeconds(20),
			NOON.plusMinutes(18).plusSeconds(30));
		Payment payment = reload(fixture);
		assertThat(payment.getReconcileCount()).isEqualTo(pickedCycles.size());
		assertThat(payment.getLastReconcileAt()).isEqualTo(lastCycle.plus(PICK_DELAY));
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("종착에 이른 결제는 대사가 다시 보지 않아 상태가 그대로다")
	@Test
	void reconcile_whenPaymentAlreadySettled_leavesItUntouched() {
		Fixture succeeded = unknownPayment();
		Payment done = succeeded.payment();
		done.succeed(approvalOf(done, succeeded.amount(), PG_TRANSACTION_ID));
		paymentPersistence.save(done);

		Fixture failed = unknownPayment();
		Payment closed = failed.payment();
		closed.failByLookup(PaymentCloseCode.PG_DECLINED,
			PgLookupAnswer.notApprovable(closed.getPaymentNumber(), closed.getAmount(), "거절"), null);
		paymentPersistence.save(closed);

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(succeeded).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(reload(succeeded).getReconcileCount()).isZero();
		assertThat(reload(failed).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(reload(failed).getReconcileCount()).isZero();
	}

	@DisplayName("여러 번 집힌 결제도 통지 시간을 넘긴 뒤까지 계속 대사 대상이 된다")
	@Test
	void reconcile_whenPickedManyTimes_keepsRecovering() {
		Fixture fixture = unknownPayment();
		Payment stale = fixture.payment();
		for (int round = 0; round < 12; round++) {
			stale.recordReconciled(round, LocalDateTime.now().minusHours(6));
		}
		stale.recordNotified(LocalDateTime.now().minusHours(3));
		paymentPersistence.save(stale);

		reconcilePaymentUseCase.reconcile();

		// 멈추면 그 결제가 활성 슬롯을 쥔 채 남아 그 주문을 영영 결제할 수 없다.
		assertThat(reload(fixture).getReconcileCount()).isEqualTo(13);
	}

	// ── 겹친 집기 ────────────────────────────────────────────────

	@DisplayName("집기가 다른 주기와 겹쳐 낙관 락에 걸리면 그 건만 건너뛰고 남은 건은 계속 집는다")
	@Test
	void reconcile_whenClaimLosesOptimisticLock_skipsOnlyThatOne() {
		Fixture contended = unknownPayment();
		Fixture remaining = unknownPayment();
		// 두 집기가 실제로 겹쳐 진 쪽이 받는 것. 값 재확인이 아니라 이 갈래를 세운다.
		willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.given(paymentRepository)
			.saveChecked(argThat(payment -> contended.payment().getId().equals(payment.getId())));

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(contended).getReconcileCount()).isZero();
		// 진 쪽에서 회차가 통째로 깨지면 뒤의 건이 그 주기에 영영 안 돌아간다.
		assertThat(reload(remaining).getReconcileCount()).isEqualTo(1);
	}

	@DisplayName("다른 주기가 먼저 집어 커밋한 건은 다시 집지 않고 그 회차의 남은 건은 계속 집는다")
	@Test
	void reconcile_whenAnotherRoundAlreadyCommittedItsClaim_skipsItAndKeepsGoing() {
		Fixture taken = unknownPayment();
		Fixture remaining = unknownPayment();

		// 목록을 받은 직후 다른 주기가 첫 건을 집어 커밋한 상황. 갱신이 이미 끝났으므로 낙관 락은 이 창을
		// 가리지 못하고, 집을 때 본 회차와 달라졌다는 것만이 그 사실을 알려 준다.
		AtomicBoolean claimedByOther = new AtomicBoolean();
		willAnswer(invocation -> {
			Object targets = invocation.callRealMethod();
			if (claimedByOther.compareAndSet(false, true)) {
				paymentService.recordReconciled(taken.payment().getId(), 0, LocalDateTime.now());
			}
			return targets;
		}).given(paymentRepository).findUnknownReconcileTargets(anyInt(), anyInt(), any());

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(taken).getReconcileCount()).isEqualTo(1);
		assertThat(reload(remaining).getReconcileCount()).isEqualTo(1);
	}

	// ── 승인을 다시 보낸다 ───────────────────────────────────────

	@DisplayName("호출 기록을 남기지 못해 나가지 않은 승인을 다시 보내 완료하고, 승인 요청 시각은 처음 값 그대로다")
	@Test
	void reconcile_whenApprovalNeverLeft_sendsItAndCompletes() {
		Payment ready = startedAttempt();
		failCallLog();
		approve(ready);
		Payment unsent = reload(ready);
		assertThat(unsent.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(gateway.approveCalls()).isZero();
		restoreCallLog();
		gateway.answerLookup(awaiting(ready));

		reconcileAfter(Duration.ofMinutes(1));

		Payment succeeded = reload(ready);
		assertThat(gateway.approvePaymentNumbers()).containsExactly(ready.getPaymentNumber());
		assertThat(gateway.approveSources()).containsExactly(PgCallSource.BATCH);
		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(succeeded.getApprovedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(succeeded.getApprovalRequestedAt()).isEqualTo(unsent.getApprovalRequestedAt());
		assertThat(orderStatus(ready)).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("연결에 실패했거나 결제사가 판단할 수 없는 오류로 답한 승인을 같은 멱등키로 다시 보내 완료한다")
	@ParameterizedTest(name = "답을 받았나={0}")
	@ValueSource(booleans = {false, true})
	void reconcile_whenFirstApprovalUndetermined_resendsWithSameKey(boolean answered) {
		Payment ready = startedAttempt();
		gateway.answerLookup(awaiting(ready));
		gateway.answerApproval(answered
			? approveError(400, "PROVIDER_ERROR", false, "일시적인 오류가 발생했습니다")
			: approveNotConnected());
		approve(ready);
		assertThat(reload(ready).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		gateway.answerApproval(approvedAnswer(reload(ready), UNIT_PRICE));

		reconcileAfter(Duration.ofMinutes(1));

		assertThat(gateway.approvePaymentNumbers())
			.containsExactly(ready.getPaymentNumber(), ready.getPaymentNumber());
		assertThat(reload(ready).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(orderStatus(ready)).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("다시 보낸 승인은 호출 기록에 새 행으로 남고 첫 승인의 기록은 바뀌지 않는다")
	@Test
	void reconcile_whenResent_addsCallLogAndKeepsFirst() {
		Payment ready = startedAttempt();
		gateway.answerApproval(approveNoAnswer());
		approve(ready);
		PgCallLog first = pgCallLogPersistence.findAll().getFirst();
		gateway.answerLookup(awaiting(ready));
		gateway.answerApproval(approvedAnswer(reload(ready), UNIT_PRICE));

		reconcileAfter(Duration.ofMinutes(1));

		List<PgCallLog> callLogs = pgCallLogPersistence.findAll();
		assertThat(callLogs).hasSize(2);
		assertThat(callLogs).filteredOn(callLog -> callLog.getId().equals(first.getId())).singleElement()
			.usingRecursiveComparison().isEqualTo(first);
		assertThat(callLogs).filteredOn(callLog -> !callLog.getId().equals(first.getId())).singleElement()
			.satisfies(resent -> {
				assertThat(resent.getPaymentId()).isEqualTo(ready.getId());
				assertThat(resent.getCallType()).isEqualTo(PgCallType.APPROVE);
				assertThat(resent.getPgIdempotencyKey()).isEqualTo(ready.getPaymentNumber());
				assertThat(resent.getResultCode()).isEqualTo("DONE");
				assertThat(resent.getRespondedAt()).isNotNull();
			});
	}

	@DisplayName("다시 보낸 승인이 주문 금액과 다른 금액으로 성립하면 받아들이지 않고 승인 금액 전부의 환불을 접수한다")
	@Test
	void reconcile_whenResentApprovalIsUnacceptable_rejectsAndOpensRefund() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(awaiting(attempt));
		gateway.answerApproval(approvedAnswer(attempt, UNIT_PRICE + 1_000));

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(refundPersistence.findAll()).singleElement().satisfies(refund -> {
			assertThat(refund.getPaymentId()).isEqualTo(attempt.getId());
			assertThat(refund.getAmount()).isEqualTo(UNIT_PRICE + 1_000);
		});
		assertThat(orderStatus(attempt)).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("첫 승인이 결제사에서 성립했지만 답을 잃은 시도는 다시 보내 첫 승인의 답을 받고 한 번의 금액으로 완료한다")
	@Test
	void reconcile_whenFirstApprovalAlreadySucceeded_completesOnce() {
		Payment ready = startedAttempt();
		gateway.loseNextApprovalAnswer();
		approve(ready);
		assertThat(reload(ready).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		gateway.answerLookup(awaiting(ready));

		reconcileAfter(Duration.ofMinutes(1));

		Payment succeeded = reload(ready);
		assertThat(gateway.approveCalls()).isEqualTo(2);
		assertThat(gateway.approvedPaymentNumbers()).containsExactly(ready.getPaymentNumber());
		assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(succeeded.getApprovedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	@DisplayName("결제 기한이 지나 만료 처리가 돈 주문도 확인 중인 시도의 승인을 다시 보내 결제 완료로 확정한다")
	@Test
	void reconcile_whenOrderDeadlinePassed_completesOrder() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		orderPersistence.moveCreatedAt(attempt.getOrderId(), LocalDateTime.now().minusDays(1));
		expireOrderService.expireOrder(attempt.getOrderId(), LocalDateTime.now());
		gateway.answerLookup(awaiting(attempt));

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(orderStatus(attempt)).isEqualTo(OrderStatus.PAID);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	// ── 승인을 다시 보내는 시간 ───────────────────────────────────

	@DisplayName("승인 요청부터 정확히 10분이면 승인을 다시 보낸다")
	@Test
	void reconcile_atExactlyTenMinutes_resends() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(awaiting(attempt));
		now.set(attempt.getApprovalRequestedAt().plusMinutes(10));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	@DisplayName("승인 요청부터 10분이 지나면 다시 보내지 않고 확인 중으로 두며, 그 뒤 결제사가 만료로 답하면 실패로 끝낸다")
	@Test
	void reconcile_afterTenMinutes_leavesPendingThenFailsOnExpiry() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(awaiting(attempt));
		now.set(attempt.getApprovalRequestedAt().plusMinutes(10).plus(1, ChronoUnit.MICROS));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

		gateway.answerLookup(lookupNotApprovable(attempt.getPaymentNumber(), UNIT_PRICE, "만료"));
		now.set(attempt.getApprovalRequestedAt().plusMinutes(30));
		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.FAILED);
	}

	@DisplayName("조회를 보낼 때 10분 안이었어도 답을 받았을 때 10분이 지났으면 다시 보내지 않는다")
	@Test
	void reconcile_whenTenMinutesPassDuringLookup_doesNotResend() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		now.set(attempt.getApprovalRequestedAt().plusMinutes(9));
		gateway.answerLookup(key -> {
			now.set(attempt.getApprovalRequestedAt().plusMinutes(11));
			return awaiting(attempt);
		});

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	// ── 승인을 다시 보내지 않는다 ─────────────────────────────────

	@DisplayName("구매자가 인증하기 전이거나 입금을 기다린다는 답, 조회에 답하지 않음에는 다시 보내지 않고 확인 중으로 둔다")
	@ParameterizedTest(name = "조회에 답했나={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenAnswerIsNotAwaitingApproval_doesNotResend(boolean answered) {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(answered
			? lookupNotFinished(attempt.getPaymentNumber(), UNIT_PRICE)
			: PgLookupResult.unanswered(false));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("다른 결제 번호의 승인 전 답에는 다시 보내지 않는다")
	@Test
	void reconcile_whenAnswerIsForOtherPaymentNumber_doesNotResend() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(lookupAwaitingApproval("PAY-nobody", UNIT_PRICE));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("회원이 결제창만 연 시도는 조회하지도 승인을 보내지도 않는다")
	@Test
	void reconcile_whenApprovalNeverRequested_doesNotCallGateway() {
		Payment ready = startedAttempt();
		gateway.answerLookup(awaiting(ready));

		reconcileAfter(Duration.ofMinutes(1));

		assertThat(gateway.lookupCalls()).isZero();
		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(ready).getStatus()).isEqualTo(PaymentStatus.READY);
	}

	@DisplayName("이유 없는 거절을 받은 시도의 승인 전 답에 실린 금액이 다르면 결제 키가 어긋난 실패로 끝내고 다시 보내지 않는다")
	@Test
	void reconcile_whenAnswerFailsAttempt_doesNotResend() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN, true);
		gateway.answerLookup(lookupAwaitingApproval(attempt.getPaymentNumber(), UNIT_PRICE + 1_000));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(reload(attempt).getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
	}

	@DisplayName("실패로 끝내야 할 답의 커밋이 실패해 확인 중으로 남아도 다시 보내지 않고, 다음 대사가 같은 답으로 실패로 끝낸다")
	@Test
	void reconcile_whenFailureCommitFails_doesNotResend() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN, true);
		gateway.answerLookup(lookupAwaitingApproval(attempt.getPaymentNumber(), UNIT_PRICE + 1_000));
		AtomicBoolean failing = new AtomicBoolean(true);
		willAnswer(invocation -> {
			Payment saving = invocation.getArgument(0);
			if (failing.get() && saving.getStatus() == PaymentStatus.FAILED) {
				throw new DataAccessResourceFailureException("저장 실패");
			}
			return invocation.callRealMethod();
		}).given(paymentRepository).saveChecked(any());

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(gateway.approveCalls()).isZero();

		failing.set(false);
		reconcileAfter(Duration.ofMinutes(1));

		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("조회하는 사이 다른 흐름이 시도를 끝냈으면 다시 보내지 않고 끝난 상태 그대로 둔다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"SUCCEEDED", "FAILED"})
	void reconcile_whenAttemptEndsDuringLookup_doesNotResend(PaymentStatus ended) {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(key -> {
			if (ended == PaymentStatus.SUCCEEDED) {
				paymentApprovalService.complete(
					attempt.getId(), attempt.getOrderId(), approvalOf(attempt, UNIT_PRICE, PG_TRANSACTION_ID));
			} else {
				paymentService.decline(attempt.getId(), "한도 초과");
			}
			return awaiting(attempt);
		});

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(ended);
	}

	@DisplayName("호출 기록을 남기지 못하면 다시 보내지 않고 확인 중으로 두며, 다음 대사가 다시 보낸다")
	@Test
	void reconcile_whenCallLogFails_resendsInNextRound() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(awaiting(attempt));
		failCallLog();

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isZero();
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

		restoreCallLog();
		reconcileAfter(Duration.ofMinutes(1));

		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	// ── 다시 보낸 승인의 답 ───────────────────────────────────────

	@DisplayName("다시 보낸 승인을 카드사가 거절하면 그 문구를 거절 사유로 담아 실패로 끝내고 같은 주문에 새 결제를 시작할 수 있다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reconcile_whenResentApprovalDeclined_failsAndFreesOrder(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);
		gateway.answerLookup(awaiting(attempt));
		gateway.answerApproval(declined("카드사에서 거절했습니다"));

		reconcilePaymentUseCase.reconcile();

		Payment failed = reload(attempt);
		assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(failed.getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
		assertThat(failed.getFailureReason()).isEqualTo("카드사에서 거절했습니다");
		assertThat(start(attempt.getMemberId(), attempt.getOrderId())).isNotEqualTo(attempt.getPaymentNumber());
	}

	@DisplayName("다시 보낸 승인의 결과를 판단할 수 없으면 이유 없는 거절 여부와 거절 사유가 마지막 답의 값이고, 쓸 문구가 없으면 비어 있다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reconcile_whenResentApprovalUndetermined_keepsLastAnswer(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);
		gateway.answerLookup(awaiting(attempt));
		gateway.answerApproval(approveError(403, "FORBIDDEN_REQUEST", true, "마지막 답의 문구"));

		reconcilePaymentUseCase.reconcile();

		Payment withReason = reload(attempt);
		assertThat(withReason.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(withReason.isRejectedWithoutReason()).isTrue();
		assertThat(withReason.getFailureReason()).isEqualTo("마지막 답의 문구");

		// 같은 키의 첫 승인을 결제사가 아직 처리 중이다. 승인 결과가 아니라 어댑터가 문구를 싣지 않는다.
		gateway.answerApproval(approveError(409, "IDEMPOTENT_REQUEST_PROCESSING", false, null));
		reconcileAfter(Duration.ofMinutes(1));

		Payment stillProcessing = reload(attempt);
		assertThat(gateway.approveCalls()).isEqualTo(2);
		assertThat(stillProcessing.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(stillProcessing.isRejectedWithoutReason()).isFalse();
		assertThat(stillProcessing.getFailureReason()).isNull();
	}

	@DisplayName("결제사에 등록된 금액이 달라 다시 보낸 승인을 이유 없이 거절당한 시도는 다음 대사가 다시 보내지 않고 결제 키가 어긋난 실패로 끝낸다")
	@Test
	void reconcile_whenRegisteredAmountDiffers_failsInNextRound() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(lookupAwaitingApproval(attempt.getPaymentNumber(), UNIT_PRICE + 1_000));
		gateway.answerApproval(approveError(403, "FORBIDDEN_REQUEST", true, null));

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

		reconcileAfter(Duration.ofMinutes(1));

		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(reload(attempt).getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
	}

	@DisplayName("다시 보낸 승인의 답을 받지 못하면 다음 대사가 다시 조회해, 승인됐다는 답이면 완료하고 승인 전이면 같은 멱등키로 다시 보낸다")
	@ParameterizedTest(name = "승인됐다는 답={0}")
	@ValueSource(booleans = {true, false})
	void reconcile_whenResentApprovalUnanswered_looksUpAgainInNextRound(boolean approved) {
		Payment attempt = pendingAttempt(PaymentStatus.IN_PROGRESS);
		gateway.answerLookup(awaiting(attempt));
		gateway.answerApproval(approveNoAnswer());

		reconcilePaymentUseCase.reconcile();

		// 보낸 그 자리에서는 다시 조회하지 않는다.
		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

		gateway.answerApproval(approvedAnswer(attempt, UNIT_PRICE));
		if (approved) {
			gateway.answerLookup(lookupApproved(
				attempt.getPaymentNumber(), attempt.getPgPaymentKey(), UNIT_PRICE, PgMethod.CARD, false));
		}
		reconcileAfter(Duration.ofMinutes(1));

		assertThat(gateway.lookupCalls()).isEqualTo(2);
		assertThat(gateway.approvePaymentNumbers()).hasSize(approved ? 1 : 2)
			.containsOnly(attempt.getPaymentNumber());
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	@DisplayName("앞 시도의 승인을 다시 보내다 예외가 나도 그 시도만 확인 중으로 남고 뒤 시도는 처리된다")
	@Test
	void reconcile_whenResendThrows_keepsProcessingTheRest() {
		Payment one = pendingAttempt(PaymentStatus.UNKNOWN);
		Payment another = pendingAttempt(PaymentStatus.UNKNOWN);
		gateway.answerLookup(key -> awaiting(key.equals(one.getPgPaymentKey()) ? one : another));
		gateway.answerApproval((payment, amount) -> {
			if (gateway.approveCalls() == 1) {
				throw new IllegalStateException("승인 호출이 깨졌다");
			}
			return approvedAnswer(payment, amount);
		});

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.approvePaymentNumbers())
			.containsExactlyInAnyOrder(one.getPaymentNumber(), another.getPaymentNumber());
		assertThat(statusOf(gateway.approvePaymentNumbers().get(0))).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(statusOf(gateway.approvePaymentNumbers().get(1))).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private static PgLookupResult awaiting(Payment attempt) {
		return lookupAwaitingApproval(attempt.getPaymentNumber(), UNIT_PRICE);
	}

	private static PgApproveResult approvedAnswer(Payment attempt, long amount) {
		return approved(attempt.getPaymentNumber(), attempt.getPgPaymentKey(), amount, PgMethod.CARD);
	}

	/** 요청이 결제사에 닿지 못했다 */
	private static PgApproveResult approveNotConnected() {
		return PgApproveResult.undetermined(false, false, null, true,
			new PgCallRecord(PgErrorType.CONNECT, null, null, "CONNECT_FAILED"));
	}

	private void failCallLog() {
		willThrow(new DataAccessResourceFailureException("기록 실패"))
			.given(pgCallLogService).startApproveCall(anyLong(), anyString(), any());
	}

	private void restoreCallLog() {
		willCallRealMethod().given(pgCallLogService).startApproveCall(anyLong(), anyString(), any());
	}

	/** 지금부터 그만큼 지난 때에 대사를 돌린다. 앞 회차가 집은 시도도 다시 집을 만큼 지나야 한다 */
	private void reconcileAfter(Duration elapsed) {
		now.set(LocalDateTime.now().plus(elapsed));
		reconcilePaymentUseCase.reconcile();
	}

	/** 그 시각에 시작한 대사를 돌린다. 대상은 시작한 시각으로 고르고 집은 시각은 조금 뒤로 남는다 */
	private void reconcileCycle(LocalDateTime startedAt) {
		willReturn(instantOf(startedAt), instantOf(startedAt.plus(PICK_DELAY))).given(clock).instant();
		reconcilePaymentUseCase.reconcile();
	}

	private static Instant instantOf(LocalDateTime time) {
		return time.atZone(ZoneId.systemDefault()).toInstant();
	}

	private void approve(Payment ready) {
		approvePaymentUseCase.approve(ready.getMemberId(), ready.getPaymentNumber(), PG_PAYMENT_KEY, UNIT_PRICE);
	}

	private String start(Long memberId, Long orderId) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			memberId, orderId, PaymentPg.TOSSPAYMENTS, "idem-" + (++uniqueSuffix))).paymentNumber();
	}

	/** 회원이 결제창만 연 시도 */
	private Payment startedAttempt() {
		Member member = saveMember();
		Order order = saveOrder(member);
		return paymentPersistence.findByPaymentNumber(start(member.getId(), order.getId())).orElseThrow();
	}

	private Payment pendingAttempt(PaymentStatus status) {
		return pendingAttempt(status, false);
	}

	/** 5분 전에 승인을 요청해 확인 중인 시도. 결과 불명이면 첫 승인의 거절 사유가 담겨 있다 */
	private Payment pendingAttempt(PaymentStatus status, boolean rejectedWithoutReason) {
		Payment started = startedAttempt();
		paymentService.markInProgress(started.getId(), "pg-key-" + (++uniqueSuffix), LocalDateTime.now().minusMinutes(5));
		if (status == PaymentStatus.UNKNOWN) {
			paymentService.markUnknown(started.getId(), rejectedWithoutReason, "첫 답의 문구");
		}
		Payment attempt = reload(started);
		assertThat(attempt.getStatus()).isEqualTo(status);
		return attempt;
	}

	private Payment reload(Payment attempt) {
		return paymentPersistence.findById(attempt.getId()).orElseThrow();
	}

	private PaymentStatus statusOf(String paymentNumber) {
		return paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow().getStatus();
	}

	private OrderStatus orderStatus(Payment attempt) {
		return orderPersistence.getOrderStatusById(attempt.getOrderId());
	}

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findById(fixture.payment().getId()).orElseThrow();
	}

	/** 승인을 부르고 응답을 못 받은 채 대사 유예를 넘긴 결제 */
	private Fixture unknownPayment() {
		return unknownPayment(LocalDateTime.now().minusMinutes(5));
	}

	private Fixture unknownPayment(LocalDateTime approvalRequestedAt) {
		Fixture fixture = readyPayment();
		Payment payment = fixture.payment();
		payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
		payment.markUnknown(false, null);
		return new Fixture(fixture.member(), fixture.order(), paymentPersistence.save(payment));
	}

	private Fixture readyPayment() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PAY-" + (++uniqueSuffix), "idem-" + uniqueSuffix, order.getTotalPrice());
		return new Fixture(member, order, paymentPersistence.save(payment));
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("reconcile-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("recon-user")));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		return orderPersistence.saveAndFlush(order);
	}

	private record Fixture(Member member, Order order, Payment payment) {

		private long amount() {
			return payment.getAmount();
		}
	}
}
