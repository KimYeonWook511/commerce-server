package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.member.domain.Member;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.dto.ApprovalResult;
import com.commerce.payment.application.dto.ApprovalStatus;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgHistoryEntry;
import com.commerce.payment.application.port.dto.PgHistoryEntryType;
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.port.dto.PgOutcome;
import com.commerce.payment.application.port.dto.PgRefundResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PgCallLogRepository;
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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;

/**
 * 환불 실행이 결제사 서킷과 맞물리는 자리를 실제 DB와 실제 서킷 위에서 확인한다. 결제사만 대역으로 둔다.
 *
 * <p>회원 흐름의 환불은 주문 취소에서, 배치 출처의 환불은 발송 배치와 환불 대사에서 시작한다. 서킷 값은 운영
 * 값(최근 20건, 최소 10건)으로 덮어쓰고, 열림·반열림은 상태 전환 메서드로 만들며, 테스트마다 서킷을 초기화한다.
 */
@SpringBootTest(properties = {
	"payment.pg.circuit-breaker.sliding-window-size=20",
	"payment.pg.circuit-breaker.minimum-number-of-calls=10"
})
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class ExecuteRefundUseCaseCircuitIntegrationTest {

	private static final int UNIT_PRICE = 10_000;
	private static final String PG_PAYMENT_ID = "pg-payment-1";
	private static final String PG_TRANSACTION_ID = "pg-cancel-tx-1";
	private static final int TRIAL_CALLS = 5;
	private static final int MINIMUM_CALLS = 10;

	@Autowired
	private CancelOrderUseCase cancelOrderUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private RequestApprovalUseCase requestApprovalUseCase;

	@MockitoSpyBean
	private PgCallGuard pgCallGuard;

	@Autowired
	private CircuitBreaker circuitBreaker;

	@Autowired
	private RefundService refundService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoSpyBean
	private PgCallLogRepository pgCallLogRepository;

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

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private static int uniqueSuffix = 0;

	private final List<CapturedLogger> capturedLoggers = new ArrayList<>();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		circuitBreaker.reset();
		capturedLoggers.add(CapturedLogger.attach(ExecuteRefundUseCase.class));
		capturedLoggers.add(CapturedLogger.attach(CancelOrderUseCase.class));
	}

	@AfterEach
	void tearDown() {
		capturedLoggers.forEach(CapturedLogger::detach);
		capturedLoggers.clear();
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, memberPersistence,
			productPersistence, orderPersistence, outboxPersistence, stockPersistence
		);
	}

	// ── 서킷이 막으면 환불을 발송 배치에 맡긴다 ─────────────────────

	@DisplayName("서킷이 열려 있으면 주문 취소의 환불을 결제사에 보내지 않고 취소 성공·환불 처리 중으로 답하며 환불은 접수 상태·시도 번호 0으로 남는다")
	@Test
	void cancel_whenCircuitOpen_leavesRefundReadyWithoutCallingGateway() {
		// Given
		PaidOrder paid = paidOrder();
		circuitBreaker.transitionToOpenState();

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		Refund refund = onlyRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(refund.getAttemptSeq()).isZero();
		assertThat(refundCallLogsOf(refund)).isEmpty();
	}

	@DisplayName("서킷 거절로 접수 상태에 남은 환불을 발송 배치가 이력 확인 없이 한 번 보내 완료한다")
	@Test
	void dispatch_whenRefundLeftReadyByCircuit_sendsItOnceAndCompletes() {
		// Given
		PaidOrder paid = paidOrder();
		circuitBreaker.transitionToOpenState();
		cancel(paid);
		givenRefundSucceeds();

		// When
		dispatchRefundUseCase.dispatch();

		// Then
		Refund refund = onlyRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), eq(PgCallSource.BATCH));
		then(paymentGatewayPort).should(never()).readHistory(any(), any(), any());
	}

	@DisplayName("서킷이 열려 있어도 발송 배치의 환불은 결제사로 나가고 서킷 상태와 센 결과 수는 그대로다")
	@Test
	void dispatch_whenCircuitOpen_sendsAsBatchWithoutTouchingCircuit() {
		// Given
		Payment payment = savePaidPayment();
		Refund refund = saveReadyRefund(payment);
		circuitBreaker.transitionToOpenState();
		CircuitSnapshot before = CircuitSnapshot.of(circuitBreaker);
		// 결제사 실패로 끝나도 서킷이 세지 않는지 보려고 응답 없음을 돌려준다.
		givenRefundResult(PgRefundResult.unanswered(true, "결제사 응답을 받지 못했다", record(PgErrorType.TIMEOUT)));

		// When
		dispatchRefundUseCase.dispatch();

		// Then
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), eq(PgCallSource.BATCH));
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(CircuitSnapshot.of(circuitBreaker)).isEqualTo(before);
	}

	@DisplayName("서킷이 열려 있어도 환불 대사는 이력에 시도가 없는 결과 불명 환불을 같은 키로 다시 보내고 서킷 상태와 센 결과 수는 그대로다")
	@Test
	void reconcile_whenCircuitOpen_resendsAsBatchWithoutTouchingCircuit() {
		// Given
		Payment payment = savePaidPayment();
		Refund refund = saveReadyRefund(payment);
		refund.markInProgress(LocalDateTime.now().minusMinutes(5));
		refund.markUnknown();
		Refund unknown = refundPersistence.save(refund);
		circuitBreaker.transitionToOpenState();
		CircuitSnapshot before = CircuitSnapshot.of(circuitBreaker);
		givenHistory(PgHistoryResult.succeeded(List.of(), "성공"));
		givenRefundResult(PgRefundResult.unanswered(true, "결제사 응답을 받지 못했다", record(PgErrorType.TIMEOUT)));

		// When
		reconcileRefundUseCase.reconcile();

		// Then
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), eq(PgCallSource.BATCH));
		assertThat(refundCallLogsOf(unknown)).singleElement()
			.satisfies(log -> assertThat(log.getPgIdempotencyKey()).isEqualTo(unknown.getPgIdempotencyKey()));
		assertThat(CircuitSnapshot.of(circuitBreaker)).isEqualTo(before);
	}

	// ── 회원 흐름의 환불 결과도 서킷이 센다 ─────────────────────────

	@DisplayName("회원 흐름의 환불이 결제사 실패로 10건 끝나면 취소는 모두 처리 중으로 답하고 서킷이 열려 다음 승인이 503을 받는다")
	@Test
	void cancel_whenMemberRefundsFaultReachMinimumCalls_opensCircuitForApproval() {
		// Given
		givenRefundResult(PgRefundResult.unanswered(true, "결제사 응답을 받지 못했다", record(PgErrorType.TIMEOUT)));

		// When
		for (int i = 0; i < MINIMUM_CALLS; i++) {
			OrderCancelResult result = cancel(paidOrder());
			assertThat(result.getStatus()).as("%d번째 취소", i + 1).isEqualTo(OrderStatus.CANCELED);
			assertThat(result.getRefundStatus()).as("%d번째 취소", i + 1)
				.isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		}

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		ReadyPayment next = readyPayment();
		assertThatThrownBy(() -> approve(next))
			.isInstanceOfSatisfying(PaymentException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("PAYMENT-503-1");
			});
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
	}

	@DisplayName("반열림에서 회원 흐름의 환불은 남은 시험 호출 자리를 쓰고, 자리가 다 찼으면 결제사를 부르지 않고 접수 상태로 남긴다")
	@Test
	void cancel_whenHalfOpen_usesTrialSlotAndLeavesReadyWhenSlotsRunOut() {
		// Given
		halfOpen();
		List<PgCallPermit> otherTrials = holdTrials(TRIAL_CALLS - 1);
		PaidOrder first = paidOrder();
		PaidOrder second = paidOrder();
		givenRefundSucceeds();

		// When
		OrderCancelResult firstResult = cancel(first);
		OrderCancelResult secondResult = cancel(second);

		// Then
		assertThat(firstResult.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(secondResult.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), any());
		assertThat(refundOf(first).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		Refund leftReady = refundOf(second);
		assertThat(leftReady.getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(leftReady.getAttemptSeq()).isZero();
		otherTrials.forEach(PgCallPermit::release);
	}

	@DisplayName("이미 취소된 주문의 같은 취소 요청은 결제사를 부르지 않고 시험 호출 자리를 남겨 다음 승인이 그 자리를 쓴다")
	@Test
	void cancel_whenSameRequestReplayed_doesNotUseTrialSlot() {
		// Given
		PaidOrder paid = paidOrder();
		givenRefundSucceeds();
		OrderCancelResult first = cancel(paid);
		halfOpen();
		List<PgCallPermit> otherTrials = holdTrials(TRIAL_CALLS - 1);
		givenApproveSucceeded();

		// When
		OrderCancelResult replayed = cancel(paid);

		// Then
		assertThat(replayed.getRefundStatus()).isEqualTo(first.getRefundStatus());
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), any());
		assertThat(approve(readyPayment()).status()).isEqualTo(ApprovalStatus.SUCCESS);
		otherTrials.forEach(PgCallPermit::release);
	}

	// ── 결과 없이 끝난 허락은 반납된다 ──────────────────────────────

	@DisplayName("반열림에서 허락받은 환불이 호출 기록을 남기지 못하면 결제사를 부르지 않고 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void cancel_whenTrialRefundFailsToSaveCallLog_releasesPermit() {
		// Given
		PaidOrder paid = paidOrder();
		halfOpen();
		willThrow(new RuntimeException("호출 기록 저장 실패")).willCallRealMethod()
			.given(pgCallLogRepository).save(any());
		givenApproveSucceeded();

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 허락받은 환불 호출이 예외로 끝나면 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void cancel_whenTrialRefundCallThrows_releasesPermit() {
		// Given
		PaidOrder paid = paidOrder();
		halfOpen();
		given(paymentGatewayPort.refund(any(), any(), any())).willThrow(new RuntimeException("환불 호출 도중 중단"));
		givenApproveSucceeded();

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isZero();
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 허락받은 환불이 진행 중 전이에 지면 결제사를 부르지 않고 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void cancel_whenTrialRefundLosesInProgressTransition_releasesPermit() {
		// Given
		PaidOrder paid = paidOrder();
		halfOpen();
		willAnswer(invocation -> {
			Object permit = invocation.callRealMethod();
			// 회원 흐름이 허락을 받은 직후 발송 배치가 먼저 같은 환불을 집는다. 회원 흐름은 접수 상태인 환불을 손에 든 채다.
			refundService.markInProgress(onlyRefund().getId(), LocalDateTime.now());
			return permit;
		}).willCallRealMethod().given(pgCallGuard).tryAcquire();
		givenApproveSucceeded();

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 초과 거절 뒤 이력 조회가 받은 허락이 조회 예외로 끝나면 그 허락을 돌려줘 남은 시험 호출로 서킷이 닫힌다")
	@Test
	void cancel_whenTrialHistoryReadThrows_releasesHistoryPermit() {
		// Given
		PaidOrder paid = paidOrder();
		halfOpen();
		givenRefundResult(exceededRejection());
		willThrow(new RuntimeException("이력 조회 도중 중단"))
			.given(paymentGatewayPort).readHistory(any(), any(PgHistoryScope.class), any());
		givenApproveSucceeded();

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		// 환불 호출의 결과 한 건만 시험 호출 결과로 들어가고, 이력 조회가 받은 자리는 돌아온다.
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(1);
		approveTrialsSucceed(TRIAL_CALLS - 1);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	// ── 같은 흐름 안의 환불 이력 조회 ───────────────────────────────

	@DisplayName("초과 거절 뒤 서킷이 열리면 이력을 읽지 않고 환불을 진행 중으로 두며, 환불 대사가 이력에서 그 시도를 찾아 다시 보내지 않고 확정한다")
	@Test
	void cancel_whenCircuitOpensBeforeHistoryRead_leavesInProgressAndReconcileSettlesFromHistory() {
		// Given
		PaidOrder paid = paidOrder();
		givenExceededThenCircuitOpens();
		OrderCancelResult result = cancel(paid);
		Refund refund = onlyRefund();

		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).readHistory(any(), any(), any());

		ageRequestedAt(refund);
		givenHistory(PgHistoryResult.succeeded(List.of(refundEntry(refund.attemptKey())), "성공"));

		// When
		reconcileRefundUseCase.reconcile();

		// Then
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), any());
	}

	@DisplayName("초과 거절 뒤 서킷이 막아 진행 중으로 남은 환불은 환불 대사가 이력에 그 시도가 없음을 확인한 뒤에만 같은 키로 다시 보낸다")
	@Test
	void cancel_whenCircuitOpensBeforeHistoryRead_reconcileResendsOnlyAfterHistoryShowsNoAttempt() {
		// Given
		PaidOrder paid = paidOrder();
		givenExceededThenCircuitOpens();
		cancel(paid);
		Refund refund = onlyRefund();
		ageRequestedAt(refund);
		givenHistory(PgHistoryResult.succeeded(List.of(), "성공"));
		givenRefundSucceeds();

		// When
		reconcileRefundUseCase.reconcile();

		// Then
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		then(paymentGatewayPort).should(times(1)).readHistory(any(), any(), eq(PgCallSource.BATCH));
		then(paymentGatewayPort).should(times(1)).refund(any(), any(), eq(PgCallSource.BATCH));
		assertThat(refundCallLogsOf(refund)).hasSize(2)
			.allSatisfy(log -> assertThat(log.getPgIdempotencyKey()).isEqualTo(refund.getPgIdempotencyKey()));
	}

	@DisplayName("초과 거절 뒤 이력 조회가 결제사 실패로 끝나면 같은 서킷이 그 조회를 실패로 세고 환불은 진행 중으로 남는다")
	@Test
	void cancel_whenHistoryReadFaultsAfterExceeded_countsItInSameCircuit() {
		// Given
		PaidOrder paid = paidOrder();
		givenRefundResult(exceededRejection());
		givenHistory(PgHistoryResult.failed(PgOutcome.UNKNOWN, true, "결제사 응답을 받지 못했다"));

		// When
		OrderCancelResult result = cancel(paid);

		// Then
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.IN_PROGRESS);
		// 결과 코드를 읽은 환불 거절은 실패로 세지 않고, 답하지 못한 이력 조회만 센다.
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(2);
		assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
		assertThat(onlyRefund().getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
	}

	// ── 서킷 거절 로그 ──────────────────────────────────────────────

	@DisplayName("서킷 거절로 환불을 발송 배치에 맡기면 환불·결제 식별자를 담은 INFO 한 줄이 stack trace 없이 남고 WARN·ERROR는 없다")
	@Test
	void cancel_whenCircuitRejectsRefund_logsSingleInfoWithIds() {
		// Given
		PaidOrder paid = paidOrder();
		circuitBreaker.transitionToOpenState();

		// When
		cancel(paid);

		// Then
		assertSingleRejectionInfo(onlyRefund(), paid.paymentId(), "발송 배치");
	}

	@DisplayName("서킷 거절로 환불 이력 조회를 건너뛰면 환불·결제 식별자를 담은 INFO 한 줄이 stack trace 없이 남고 WARN·ERROR는 없다")
	@Test
	void cancel_whenCircuitRejectsHistoryRead_logsSingleInfoWithIds() {
		// Given
		PaidOrder paid = paidOrder();
		givenExceededThenCircuitOpens();

		// When
		cancel(paid);

		// Then
		assertSingleRejectionInfo(onlyRefund(), paid.paymentId(), "환불 대사");
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private OrderCancelResult cancel(PaidOrder paid) {
		return cancelOrderUseCase.cancel(paid.memberId(), paid.orderId(), paid.cancelKey(), List.of());
	}

	private ApprovalResult approve(ReadyPayment ready) {
		return requestApprovalUseCase.approve(ready.memberId(), ready.paymentKey(), PG_PAYMENT_ID);
	}

	private void halfOpen() {
		circuitBreaker.transitionToOpenState();
		circuitBreaker.transitionToHalfOpenState();
	}

	/** 결과가 아직 안 온 시험 호출 자리를 미리 쥔다 */
	private List<PgCallPermit> holdTrials(int count) {
		List<PgCallPermit> permits = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			permits.add(pgCallGuard.tryAcquire().orElseThrow());
		}
		return permits;
	}

	/** 새 결제들의 승인을 차례로 보내 모두 시험 호출로 나가 성공하는지 본다 */
	private void approveTrialsSucceed(int count) {
		for (int i = 0; i < count; i++) {
			assertThat(approve(readyPayment()).status()).as("%d번째 시험 호출", i + 1).isEqualTo(ApprovalStatus.SUCCESS);
		}
	}

	/** 환불 가능 금액 초과 거절을 받은 직후 다른 호출들의 실패로 서킷이 열린다 */
	private void givenExceededThenCircuitOpens() {
		given(paymentGatewayPort.refund(any(), any(), any())).willAnswer(invocation -> {
			circuitBreaker.transitionToOpenState();
			return exceededRejection();
		});
	}

	private void assertSingleRejectionInfo(Refund refund, Long paymentId, String handedTo) {
		assertThat(capturedLoggers.get(0).events()).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.INFO);
			assertThat(event.getThrowableProxy()).isNull();
			assertThat(event.getFormattedMessage())
				.contains(handedTo)
				.contains("refundId=" + refund.getId())
				.contains("paymentId=" + paymentId);
		});
		assertThat(capturedLoggers).flatMap(CapturedLogger::events)
			.noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
	}

	/** 부른 지 대사 유예가 지나 환불 대사가 집는 건으로 만든다 */
	private void ageRequestedAt(Refund refund) {
		Refund stored = reload(refund);
		ReflectionTestUtils.setField(stored, "lastRequestedAt", LocalDateTime.now().minusMinutes(5));
		refundPersistence.save(stored);
	}

	private void givenRefundSucceeds() {
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", respondedRecord("Success")));
	}

	private void givenRefundResult(PgRefundResult result) {
		given(paymentGatewayPort.refund(any(), any(), any())).willReturn(result);
	}

	private void givenHistory(PgHistoryResult history) {
		given(paymentGatewayPort.readHistory(any(), any(PgHistoryScope.class), any())).willReturn(history);
	}

	private void givenApproveSucceeded() {
		given(paymentGatewayPort.approve(any(Payment.class))).willAnswer(approveSucceededAnswer());
	}

	/** 부른 결제의 키와 회원으로 승인 성공을 돌려준다. 결제마다 다시 심지 않아도 된다 */
	private Answer<PgApproveResult> approveSucceededAnswer() {
		return invocation -> {
			Payment payment = invocation.getArgument(0);
			return PgApproveResult.succeeded(
				payment.getPaymentKey(), String.valueOf(payment.getMemberId()), payment.getAmount(), "hist-1", "성공",
				respondedRecord("Success"));
		};
	}

	/** 환불 가능 금액을 넘는다는 거절. 결과 코드를 읽은 답이라 결제사 실패가 아니다 */
	private PgRefundResult exceededRejection() {
		return PgRefundResult.terminalFailure(
			RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED, "취소 요청 금액이 잔여 금액을 넘음",
			respondedRecord("CancelAmountExceeded"));
	}

	private PgHistoryEntry refundEntry(String refundAttemptKey) {
		return new PgHistoryEntry(PgHistoryEntryType.REFUND, true, UNIT_PRICE, LocalDateTime.now(),
			null, refundAttemptKey, PG_TRANSACTION_ID);
	}

	private PgCallRecord respondedRecord(String resultCode) {
		return new PgCallRecord(PgErrorType.NONE, resultCode, 200, "{\"code\":\"" + resultCode + "\"}");
	}

	private PgCallRecord record(PgErrorType errorType) {
		return new PgCallRecord(errorType, null, null, null);
	}

	private Refund onlyRefund() {
		List<Refund> refunds = refundPersistence.findAll();
		assertThat(refunds).hasSize(1);
		return refunds.get(0);
	}

	private Refund refundOf(PaidOrder paid) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getPaymentId().equals(paid.paymentId()))
			.findFirst()
			.orElseThrow();
	}

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}

	private List<PgCallLog> refundCallLogsOf(Refund refund) {
		return pgCallLogPersistence.findAll().stream()
			.filter(log -> refund.getId().equals(log.getRefundId()))
			.toList();
	}

	/** 결제가 끝난 주문. 취소하면 그 결제의 환불이 생긴다 */
	private PaidOrder paidOrder() {
		int suffix = ++uniqueSuffix;
		Member member = saveMember();
		Product product = saveProduct();
		Order order = Order.create(member.getId());
		order.addOrderItem(product.getId(), 1, UNIT_PRICE);
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);
		stockPersistence.save(Stock.create(product.getId(), 0));

		Payment payment = Payment.start(savedOrder.getId(), member.getId(), PaymentPg.NAVERPAY,
			"PK-RCB-" + suffix, "idem-rcb-" + suffix, UNIT_PRICE);
		payment.markInProgress("pg-payment-rcb-" + suffix, LocalDateTime.now());
		payment.succeed(UNIT_PRICE, "pg-tx-rcb-" + suffix);
		Payment savedPayment = paymentPersistence.save(payment);
		return new PaidOrder(member.getId(), savedOrder.getId(), savedPayment.getId(), "cancel-rcb-" + suffix);
	}

	/** 승인을 기다리는 결제. 시험 호출과 서킷 거절을 승인으로 확인할 때 쓴다 */
	private ReadyPayment readyPayment() {
		int suffix = ++uniqueSuffix;
		Member member = saveMember();
		Product product = saveProduct();
		Order order = Order.create(member.getId());
		order.addOrderItem(product.getId(), 1, UNIT_PRICE);
		Order savedOrder = orderPersistence.saveAndFlush(order);
		Payment payment = Payment.start(savedOrder.getId(), member.getId(), PaymentPg.NAVERPAY,
			"PAY-RCB-" + suffix, "idem-approve-rcb-" + suffix, savedOrder.getTotalPrice());
		paymentPersistence.save(payment);
		return new ReadyPayment(member.getId(), payment.getPaymentKey());
	}

	/** 주문을 거치지 않은 결제 완료 결제. 배치 출처의 환불을 확인할 때 쓴다 */
	private Payment savePaidPayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			900L + suffix, 900L + suffix, PaymentPg.NAVERPAY, "PK-BATCH-" + suffix, "idem-batch-" + suffix, UNIT_PRICE);
		payment.markInProgress("pg-payment-batch-" + suffix, LocalDateTime.now());
		payment.succeed(UNIT_PRICE, "pg-tx-batch-" + suffix);
		return paymentPersistence.save(payment);
	}

	private Refund saveReadyRefund(Payment payment) {
		Refund refund = payment.openRefund(
			Optional.empty(), UNIT_PRICE, RefundReason.ORDER_CANCELED, "IDEM-BATCH-" + uniqueSuffix);
		Refund saved = refundPersistence.save(refund);
		paymentPersistence.save(payment);
		return saved;
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser("refund-cb-" + (++uniqueSuffix) + "@example.com", "password123", "refund-user"));
	}

	private Product saveProduct() {
		return productPersistence.save(
			Product.create("상품-rcb-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
	}

	private record PaidOrder(Long memberId, Long orderId, Long paymentId, String cancelKey) {
	}

	private record ReadyPayment(Long memberId, String paymentKey) {
	}

	/** 서킷이 센 결과. 배치 호출이 서킷을 건드리지 않았는지 앞뒤로 비교한다 */
	private record CircuitSnapshot(State state, int bufferedCalls, int failedCalls) {

		static CircuitSnapshot of(CircuitBreaker circuitBreaker) {
			return new CircuitSnapshot(circuitBreaker.getState(),
				circuitBreaker.getMetrics().getNumberOfBufferedCalls(),
				circuitBreaker.getMetrics().getNumberOfFailedCalls());
		}
	}

	/** 테스트 프로필의 루트가 WARN이라 INFO를 보려면 그 로거만 잠시 INFO로 연다 */
	private record CapturedLogger(Logger logger, Level previousLevel, ListAppender<ILoggingEvent> appender) {

		static CapturedLogger attach(Class<?> type) {
			Logger logger = (Logger)LoggerFactory.getLogger(type);
			Level previous = logger.getLevel();
			logger.setLevel(Level.INFO);
			ListAppender<ILoggingEvent> appender = new ListAppender<>();
			appender.start();
			logger.addAppender(appender);
			return new CapturedLogger(logger, previous, appender);
		}

		List<ILoggingEvent> events() {
			return appender.list;
		}

		void detach() {
			logger.detachAppender(appender);
			logger.setLevel(previousLevel);
		}
	}
}
