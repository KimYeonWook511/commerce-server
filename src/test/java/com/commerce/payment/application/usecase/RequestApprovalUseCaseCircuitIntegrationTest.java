package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.common.exception.ErrorCategoryHttpStatus;
import com.commerce.member.domain.Member;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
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
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.port.dto.PgOutcome;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.PgCallLogRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;

/**
 * 승인 흐름이 결제사 서킷과 맞물리는 자리를 실제 DB와 실제 서킷 위에서 확인한다. 결제사만 대역으로 둔다.
 *
 * <p>서킷 값은 운영 값(최근 20건, 최소 10건)으로 덮어쓴다. 열림·반열림은 30초를 기다리지 않고 상태 전환
 * 메서드로 만들며, 테스트마다 서킷을 초기화한다.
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
	RefundPersistenceTestSupport.class
})
class RequestApprovalUseCaseCircuitIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final String PG_PAYMENT_ID = "pg-payment-1";
	private static final int TRIAL_CALLS = 5;
	private static final int MINIMUM_CALLS = 10;
	private static final int WINDOW_SIZE = 20;
	/** 읽기 제한 시간(10초)보다 한참 짧지만 평소보다 느린 응답 */
	private static final long SLOW_RESPONSE_MILLIS = 100;

	@Autowired
	private RequestApprovalUseCase requestApprovalUseCase;

	@Autowired
	private PgCallGuard pgCallGuard;

	@Autowired
	private CircuitBreaker circuitBreaker;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private ExpireOrderService expireOrderService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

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

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void resetCircuit() {
		circuitBreaker.reset();
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, outboxPersistence
		);
	}

	// ── 승인 전 서킷 거절 ────────────────────────────────────────

	@DisplayName("서킷이 열려 있으면 결제사를 부르지 않고 503으로 거절하며 결제는 승인 전 그대로이고 호출 기록이 없다")
	@Test
	void approve_whenCircuitOpen_rejectsWithoutCallingGatewayAndKeepsReady() {
		// Given
		Fixture fixture = readyPayment();
		circuitBreaker.transitionToOpenState();

		// When / Then
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOfSatisfying(PaymentException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("PAYMENT-503-1");
				assertThat(ErrorCategoryHttpStatus.of(ex.getErrorCode().getCategory()))
					.isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
			});

		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(pgCallLogPersistence.findAll()).isEmpty();
	}

	@DisplayName("서킷 거절로 503을 받은 결제는 서킷이 닫힌 뒤 같은 승인으로 성공한다")
	@Test
	void approve_afterCircuitRejectionAndClose_succeedsWithSameApproval() {
		// Given
		Fixture fixture = readyPayment();
		circuitBreaker.transitionToOpenState();
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE.getMessage());
		circuitBreaker.transitionToClosedState();
		givenApproveSucceeded();

		// When
		ApprovalResult result = approve(fixture);

		// Then
		assertThat(result.status()).isEqualTo(ApprovalStatus.SUCCESS);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.PAID);
	}

	// ── 이미 결과가 난 결제는 서킷과 상관없이 지금 응답 ─────────────

	@DisplayName("서킷이 열려 있어도 이미 성공한 결제의 승인은 앞선 성공 결과를 받는다")
	@Test
	void approve_whenCircuitOpenAndPaymentSucceeded_returnsPreviousSuccess() {
		// Given
		Fixture fixture = readyPayment();
		givenApproveSucceeded();
		approve(fixture);
		circuitBreaker.transitionToOpenState();

		// When
		ApprovalResult result = approve(fixture);

		// Then
		assertThat(result.status()).isEqualTo(ApprovalStatus.SUCCESS);
		assertThat(result.pgPaymentId()).isEqualTo(PG_PAYMENT_ID);
		then(paymentGatewayPort).should(times(1)).approve(any(Payment.class));
	}

	@DisplayName("서킷이 열려 있어도 진행 중인 결제의 승인은 결과 확인 중으로 답한다")
	@Test
	void approve_whenCircuitOpenAndPaymentInProgress_answersResultPending() {
		// Given
		Fixture fixture = readyPayment();
		Payment payment = fixture.payment();
		payment.markInProgress(PG_PAYMENT_ID, LocalDateTime.now());
		paymentPersistence.save(payment);
		circuitBreaker.transitionToOpenState();

		// When / Then
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
	}

	@DisplayName("서킷이 열려 있어도 결과 불명인 결제의 승인은 결과 확인 중으로 답한다")
	@Test
	void approve_whenCircuitOpenAndPaymentUnknown_answersResultPending() {
		// Given
		Fixture fixture = readyPayment();
		Payment payment = fixture.payment();
		payment.markInProgress(PG_PAYMENT_ID, LocalDateTime.now());
		payment.markUnknown();
		paymentPersistence.save(payment);
		circuitBreaker.transitionToOpenState();

		// When / Then
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
	}

	@DisplayName("서킷이 열려 있어도 실패로 종결된 결제의 승인은 종결된 시도로 답한다")
	@Test
	void approve_whenCircuitOpenAndPaymentFailed_answersAttemptClosed() {
		// Given
		Fixture fixture = readyPayment();
		Payment payment = fixture.payment();
		payment.markInProgress(PG_PAYMENT_ID, LocalDateTime.now());
		payment.fail(PaymentCloseCode.PG_DECLINED, "거절");
		paymentPersistence.save(payment);
		circuitBreaker.transitionToOpenState();

		// When / Then
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED.getMessage());
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
	}

	@DisplayName("서킷이 열려 있어도 주문 만료로 종결된 결제의 승인은 재주문 안내로 답한다")
	@Test
	void approve_whenCircuitOpenAndOrderExpired_answersOrderExpired() {
		// Given
		Fixture fixture = readyPayment();
		expireOrderService.expireOrder(fixture.order().getId(), LocalDateTime.now());
		circuitBreaker.transitionToOpenState();

		// When / Then
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_ORDER_EXPIRED.getMessage());
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
	}

	// ── 반열림 허락이 결과 없이 끝나도 반납된다 ─────────────────────

	@DisplayName("반열림에서 허락받은 승인이 진행 중 전이에 지면 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void approve_whenTrialLosesInProgressTransition_releasesPermit() {
		// Given
		Fixture loser = readyPayment();
		halfOpen();
		willAnswer(invocation -> {
			Object read = invocation.callRealMethod();
			// 이 요청이 결제를 읽은 뒤 다른 요청이 먼저 진행 중 전이를 커밋한다.
			paymentService.markInProgress(loser.payment().getId(), PG_PAYMENT_ID, LocalDateTime.now());
			return read;
		}).willCallRealMethod().given(paymentRepository).findByPaymentKeyAndMemberId(any(), any());
		givenApproveSucceeded();

		// When
		assertThatThrownBy(() -> approve(loser))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());

		// Then
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 허락받은 승인이 호출 기록을 남기지 못하면 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void approve_whenTrialFailsToSaveCallLog_releasesPermit() {
		// Given
		Fixture fixture = readyPayment();
		halfOpen();
		willThrow(new RuntimeException("호출 기록 저장 실패")).willCallRealMethod()
			.given(pgCallLogRepository).save(any());
		givenApproveSucceeded();

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());

		// Then
		then(paymentGatewayPort).should(never()).approve(any(Payment.class));
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 허락받은 승인 호출이 예외로 끝나면 허락을 돌려줘 뒤의 시험 호출 5건으로 서킷이 닫힌다")
	@Test
	void approve_whenTrialGatewayCallThrows_releasesPermit() {
		// Given
		Fixture fixture = readyPayment();
		halfOpen();
		given(paymentGatewayPort.approve(any(Payment.class)))
			.willThrow(new RuntimeException("승인 호출 도중 중단"))
			.willAnswer(succeededAnswer());

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(RuntimeException.class)
			.hasMessage("승인 호출 도중 중단");

		// Then
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isZero();
		approveTrialsSucceed(TRIAL_CALLS);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("반열림에서 이력 조회가 받은 허락이 조회 예외로 끝나면 그 허락을 돌려줘 남은 시험 호출로 서킷이 닫힌다")
	@Test
	void approve_whenTrialHistoryReadThrows_releasesHistoryPermit() {
		// Given
		Fixture fixture = readyPayment();
		halfOpen();
		given(paymentGatewayPort.approve(any(Payment.class)))
			.willReturn(PgApproveResult.unsettled("이미 진행 중인 결제", respondedRecord("AlreadyOnGoing")))
			.willAnswer(succeededAnswer());
		willThrow(new RuntimeException("이력 조회 도중 중단"))
			.given(paymentGatewayPort).readHistory(any(Payment.class), any(PgHistoryScope.class), any());

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(RuntimeException.class)
			.hasMessage("이력 조회 도중 중단");

		// Then
		// 승인 호출의 결과 한 건만 시험 호출 결과로 들어가고, 이력 조회가 받은 자리는 돌아온다.
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(1);
		approveTrialsSucceed(TRIAL_CALLS - 1);
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	// ── 무엇을 결제사 실패로 세나 ──────────────────────────────────

	@DisplayName("결제사가 제대로 답하지 못한 승인은 종류마다 실패로 세어져 10번째 결과 뒤 서킷이 열린다")
	@Test
	void approve_whenGatewayFaultsReachMinimumCalls_opensCircuit() {
		// Given
		List<ApprovalEnding> faults = List.of(
			new ApprovalEnding("연결 실패", PgApproveResult.retryableFailure(false, true,
				"결제사에 연결하지 못했다", record(PgErrorType.CONNECT, null, null)), PaymentStatus.FAILED),
			new ApprovalEnding("읽기 제한 시간 초과", PgApproveResult.unanswered(true,
				"결제사 응답을 받지 못했다", record(PgErrorType.TIMEOUT, null, null)), PaymentStatus.UNKNOWN),
			new ApprovalEnding("HTTP 500", PgApproveResult.unanswered(true,
				"결제사가 오류 상태로 답했다: 500", record(PgErrorType.HTTP, 500, "{}")), PaymentStatus.UNKNOWN),
			new ApprovalEnding("HTTP 503", PgApproveResult.unanswered(true,
				"결제사가 오류 상태로 답했다: 503", record(PgErrorType.HTTP, 503, null)), PaymentStatus.UNKNOWN),
			new ApprovalEnding("HTTP 429", PgApproveResult.retryableFailure(false, true,
				"결제사가 오류 상태로 답했다: 429", record(PgErrorType.HTTP, 429, null)), PaymentStatus.FAILED),
			new ApprovalEnding("읽을 수 없는 2xx 본문", PgApproveResult.unanswered(true,
				"승인 응답을 읽지 못했다", record(PgErrorType.PARSE, 200, "<html>")), PaymentStatus.UNKNOWN)
		);

		// When
		for (int i = 0; i < MINIMUM_CALLS; i++) {
			ApprovalEnding fault = faults.get(i % faults.size());
			assertThat(circuitBreaker.getState()).as("%s 앞", fault.label()).isEqualTo(State.CLOSED);
			Fixture fixture = readyPayment();
			given(paymentGatewayPort.approve(any(Payment.class))).willReturn(fault.result());

			assertThatThrownBy(() -> approve(fixture)).isInstanceOf(PaymentException.class);

			assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).as(fault.label()).isEqualTo(i + 1);
			assertThat(reload(fixture).getStatus()).as(fault.label()).isEqualTo(fault.settledAs());
		}

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		Fixture next = readyPayment();
		assertThatThrownBy(() -> approve(next))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE.getMessage());
		then(paymentGatewayPort).should(times(MINIMUM_CALLS)).approve(any(Payment.class));
		then(paymentGatewayPort).should(never()).readHistory(any(Payment.class), any(PgHistoryScope.class), any());
	}

	@DisplayName("결제사 승인 거절과 우리 쪽 요청·설정 문제는 20건이 모여도 실패로 세지 않고 각 결제는 지금 규칙대로 처리된다")
	@Test
	void approve_whenDeclinedOrOurSideProblems_keepsCircuitClosed() {
		// Given
		List<ApprovalEnding> endings = List.of(
			new ApprovalEnding("카드 거절", PgApproveResult.terminalFailure(true,
				"결제사·은행 오류로 승인 거절", respondedRecord("Fail")), PaymentStatus.FAILED),
			new ApprovalEnding("잔액 부족", PgApproveResult.terminalFailure(true,
				"충전 계좌 잔고 부족", respondedRecord("NotEnoughAccountBalance")), PaymentStatus.FAILED),
			new ApprovalEnding("점검 중", PgApproveResult.retryableFailure(true, false,
				"서비스 점검 중", respondedRecord("MaintenanceOngoing")), PaymentStatus.FAILED),
			new ApprovalEnding("승인 가능 시간 초과", PgApproveResult.approvalWindowClosed(
				"승인 가능 시간 초과", respondedRecord("TimeExpired")), PaymentStatus.FAILED),
			new ApprovalEnding("모르는 결과 코드", PgApproveResult.unsettled(
				"모르는 승인 응답 코드", respondedRecord("SomethingNew")), PaymentStatus.UNKNOWN),
			new ApprovalEnding("상세가 빈 성공 코드", PgApproveResult.unsettled(
				"승인 응답 본문이 비어 결과를 확인해야 한다", respondedRecord("Success")), PaymentStatus.UNKNOWN),
			new ApprovalEnding("HTTP 401", PgApproveResult.retryableFailure(false, false,
				"결제사가 오류 상태로 답했다: 401", record(PgErrorType.HTTP, 401, null)), PaymentStatus.FAILED),
			new ApprovalEnding("HTTP 403", PgApproveResult.retryableFailure(false, false,
				"결제사가 오류 상태로 답했다: 403", record(PgErrorType.HTTP, 403, null)), PaymentStatus.FAILED),
			new ApprovalEnding("본문 없는 HTTP 409", PgApproveResult.unanswered(false,
				"결제사가 오류 상태로 답했다: 409", record(PgErrorType.HTTP, 409, null)), PaymentStatus.UNKNOWN),
			new ApprovalEnding("본문을 읽을 수 없는 HTTP 409", PgApproveResult.unanswered(false,
				"승인 응답을 읽지 못했다", record(PgErrorType.PARSE, 409, "<html>")), PaymentStatus.UNKNOWN),
			new ApprovalEnding("HTTP 3xx", PgApproveResult.unanswered(false,
				"결제사가 오류 상태로 답했다: 302", record(PgErrorType.HTTP, 302, null)), PaymentStatus.UNKNOWN)
		);
		// 결과 코드는 읽었지만 결과를 정하지 못한 두 갈래만 이력을 읽는다. 이력에도 없어 결과 불명으로 남는다.
		givenHistory(PgHistoryResult.succeeded(List.of(), "성공"));
		int historyReads = 0;

		// When
		for (int i = 0; i < WINDOW_SIZE; i++) {
			ApprovalEnding ending = endings.get(i % endings.size());
			Fixture fixture = readyPayment();
			given(paymentGatewayPort.approve(any(Payment.class))).willReturn(ending.result());
			if (ending.result().outcome() == PgOutcome.UNKNOWN && ending.result().answered()) {
				historyReads++;
			}

			assertThatThrownBy(() -> approve(fixture)).isInstanceOf(PaymentException.class);

			assertThat(reload(fixture).getStatus()).as(ending.label()).isEqualTo(ending.settledAs());
			assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).as(ending.label()).isZero();
		}

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
		then(paymentGatewayPort).should(times(historyReads))
			.readHistory(any(Payment.class), any(PgHistoryScope.class), any());
		Fixture next = readyPayment();
		givenApproveSucceeded();
		assertThat(approve(next).status()).isEqualTo(ApprovalStatus.SUCCESS);
		then(paymentGatewayPort).should(times(WINDOW_SIZE + 1)).approve(any(Payment.class));
	}

	@DisplayName("읽기 제한 시간 안에 온 느린 성공은 20건이 모여도 실패로 세지 않는다")
	@Test
	void approve_whenSlowSuccessesWithinReadTimeout_keepsCircuitClosed() {
		// Given
		Answer<PgApproveResult> succeeded = succeededAnswer();
		given(paymentGatewayPort.approve(any(Payment.class))).willAnswer(invocation -> {
			Thread.sleep(SLOW_RESPONSE_MILLIS);
			return succeeded.answer(invocation);
		});

		// When
		for (int i = 0; i < WINDOW_SIZE; i++) {
			assertThat(approve(readyPayment()).status()).isEqualTo(ApprovalStatus.SUCCESS);
		}

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(WINDOW_SIZE);
		assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
		assertThat(circuitBreaker.getMetrics().getNumberOfSlowCalls()).isZero();
	}

	// ── 같은 흐름 안의 이력 조회 ───────────────────────────────────

	@DisplayName("승인 호출 사이 서킷이 열리면 이력을 읽지 않고 결과 불명으로 두며 503이 아니라 결과 확인 중으로 답한다")
	@Test
	void approve_whenCircuitOpensBeforeHistoryRead_leavesUnknownWithoutReadingHistory() {
		// Given
		Fixture fixture = readyPayment();
		given(paymentGatewayPort.approve(any(Payment.class))).willAnswer(invocation -> {
			// 승인 호출이 나가 있는 사이 다른 호출들의 실패로 서킷이 열린다.
			circuitBreaker.transitionToOpenState();
			return PgApproveResult.unsettled("이미 진행 중인 결제", respondedRecord("AlreadyOnGoing"));
		});

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());

		// Then
		then(paymentGatewayPort).should(never()).readHistory(any(Payment.class), any(PgHistoryScope.class), any());
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(pgCallLogPersistence.findAll()).hasSize(1);
	}

	@DisplayName("반열림의 시험 호출 자리를 이 승인까지 모두 쓰면 이력을 읽지 않고 결과 불명으로 둔다")
	@Test
	void approve_whenHalfOpenTrialsExhaustedBeforeHistoryRead_leavesUnknownWithoutReadingHistory() {
		// Given
		Fixture fixture = readyPayment();
		halfOpen();
		List<PgCallPermit> otherTrials = new ArrayList<>();
		for (int i = 0; i < TRIAL_CALLS - 1; i++) {
			otherTrials.add(pgCallGuard.tryAcquire().orElseThrow());
		}
		given(paymentGatewayPort.approve(any(Payment.class)))
			.willReturn(PgApproveResult.unsettled("이미 진행 중인 결제", respondedRecord("AlreadyOnGoing")));

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());

		// Then
		then(paymentGatewayPort).should(never()).readHistory(any(Payment.class), any(PgHistoryScope.class), any());
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(pgCallLogPersistence.findAll()).hasSize(1);
		otherTrials.forEach(PgCallPermit::release);
	}

	@DisplayName("이력 조회의 결제사 실패도 같은 서킷이 세어 승인 5건과 이력 조회 5건 뒤 서킷이 열린다")
	@Test
	void approve_whenHistoryReadsFault_countsThemInSameCircuit() {
		// Given
		given(paymentGatewayPort.approve(any(Payment.class)))
			.willReturn(PgApproveResult.unsettled("이미 진행 중인 결제", respondedRecord("AlreadyOnGoing")));
		givenHistory(PgHistoryResult.failed(PgOutcome.UNKNOWN, true, "결제사 응답을 받지 못했다"));

		// When
		for (int i = 0; i < MINIMUM_CALLS / 2; i++) {
			Fixture fixture = readyPayment();
			assertThatThrownBy(() -> approve(fixture))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());
		}

		// Then
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(MINIMUM_CALLS);
		assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(MINIMUM_CALLS / 2);
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		Fixture next = readyPayment();
		assertThatThrownBy(() -> approve(next))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE.getMessage());
	}

	// ── 승인 반려의 환불 ─────────────────────────────────────────

	@DisplayName("승인 응답을 받은 뒤 서킷이 열리면 주문을 받을 수 없어 반려한 결제의 환불을 결제사에 보내지 않고 반려 응답은 그대로이며 환불은 접수 상태·시도 번호 0으로 남는다")
	@Test
	void approve_whenCircuitOpensBeforeRefundOfOrderNotPayableRejection_leavesRefundReady() {
		// Given
		Fixture fixture = readyPaymentOnCanceledOrder();
		givenApproveSucceededThenCircuitOpens(fixture.payment().getAmount());

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_APPROVAL_FAILED.getMessage());

		// Then
		Payment payment = reload(fixture);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_NOT_PAYABLE);
		assertRefundLeftReadyWithoutCall();
	}

	@DisplayName("승인 응답을 받은 뒤 서킷이 열리면 금액이 어긋나 반려한 결제의 환불을 결제사에 보내지 않고 반려 응답은 그대로이며 환불은 접수 상태·시도 번호 0으로 남는다")
	@Test
	void approve_whenCircuitOpensBeforeRefundOfAmountMismatchRejection_leavesRefundReady() {
		// Given
		Fixture fixture = readyPayment();
		givenApproveSucceededThenCircuitOpens(fixture.payment().getAmount() + 2_000);

		// When
		assertThatThrownBy(() -> approve(fixture))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_AMOUNT_MISMATCH.getMessage());

		// Then
		Payment payment = reload(fixture);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.AMOUNT_MISMATCH);
		assertRefundLeftReadyWithoutCall();
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private ApprovalResult approve(Fixture fixture) {
		return requestApprovalUseCase.approve(
			fixture.member().getId(), fixture.payment().getPaymentKey(), PG_PAYMENT_ID);
	}

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findById(fixture.payment().getId()).orElseThrow();
	}

	private void halfOpen() {
		circuitBreaker.transitionToOpenState();
		circuitBreaker.transitionToHalfOpenState();
	}

	/** 새 결제들의 승인을 차례로 보내 모두 시험 호출로 나가 성공하는지 본다 */
	private void approveTrialsSucceed(int count) {
		for (int i = 0; i < count; i++) {
			assertThat(approve(readyPayment()).status()).as("%d번째 시험 호출", i + 1).isEqualTo(ApprovalStatus.SUCCESS);
		}
	}

	private void givenApproveSucceeded() {
		given(paymentGatewayPort.approve(any(Payment.class))).willAnswer(succeededAnswer());
	}

	/** 부른 결제의 키와 회원으로 승인 성공을 돌려준다. 결제마다 다시 심지 않아도 된다 */
	private Answer<PgApproveResult> succeededAnswer() {
		return invocation -> {
			Payment payment = invocation.getArgument(0);
			return PgApproveResult.succeeded(
				payment.getPaymentKey(), String.valueOf(payment.getMemberId()), payment.getAmount(), "hist-1", "성공",
				respondedRecord("Success"));
		};
	}

	/**
	 * 승인 호출이 나가 있는 사이 다른 호출들의 실패로 서킷이 열리고, 결제사는 승인을 돌려준다. 승인 허락은
	 * 이 응답으로 결과를 알리므로, 뒤이은 반려 환불은 열린 서킷에 새 허락을 받아야 한다.
	 */
	private void givenApproveSucceededThenCircuitOpens(int approvedAmount) {
		given(paymentGatewayPort.approve(any(Payment.class))).willAnswer(invocation -> {
			circuitBreaker.transitionToOpenState();
			Payment payment = invocation.getArgument(0);
			return PgApproveResult.succeeded(
				payment.getPaymentKey(), String.valueOf(payment.getMemberId()), approvedAmount, "hist-1", "성공",
				respondedRecord("Success"));
		});
	}

	private void assertRefundLeftReadyWithoutCall() {
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		List<Refund> refunds = refundPersistence.findAll();
		assertThat(refunds).hasSize(1);
		assertThat(refunds.get(0).getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(refunds.get(0).getAttemptSeq()).isZero();
		// 승인 호출의 기록 한 건만 남는다.
		assertThat(pgCallLogPersistence.findAll()).hasSize(1);
	}

	private void givenHistory(PgHistoryResult history) {
		given(paymentGatewayPort.readHistory(any(Payment.class), any(PgHistoryScope.class), any())).willReturn(history);
	}

	private PgCallRecord respondedRecord(String resultCode) {
		return new PgCallRecord(PgErrorType.NONE, resultCode, 200, "{\"code\":\"" + resultCode + "\"}");
	}

	private PgCallRecord record(PgErrorType errorType, Integer httpStatus, String rawResponse) {
		return new PgCallRecord(errorType, null, httpStatus, rawResponse);
	}

	private Fixture readyPayment() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.NAVERPAY,
			"PAY-CB-" + (++uniqueSuffix), "idem-cb-" + uniqueSuffix, order.getTotalPrice());
		return new Fixture(member, order, paymentPersistence.save(payment));
	}

	/** 주문 만료가 남기는 것과 같은 취소 상태의 주문에 승인 전 결제가 서 있다 */
	private Fixture readyPaymentOnCanceledOrder() {
		Fixture fixture = readyPayment();
		Order order = orderPersistence.findById(fixture.order().getId()).orElseThrow();
		order.cancelBeforePayment();
		orderPersistence.saveAndFlush(order);
		return fixture;
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser("approve-cb-" + (++uniqueSuffix) + "@example.com", "password123", "approve-user"));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-cb-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = Order.create(member.getId());
		order.addOrderItem(product.getId(), 1, UNIT_PRICE);
		return orderPersistence.saveAndFlush(order);
	}

	private record Fixture(Member member, Order order, Payment payment) {
	}

	/**
	 * 승인 호출이 끝나는 한 가지 모습. 결제사 결과는 어댑터가 그 응답에서 만드는 값 그대로다.
	 *
	 * @param settledAs 지금 규칙대로 처리된 뒤 결제의 상태
	 */
	private record ApprovalEnding(String label, PgApproveResult result, PaymentStatus settledAs) {
	}
}
