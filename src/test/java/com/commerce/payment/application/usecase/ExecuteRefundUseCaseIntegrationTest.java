package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgHistoryEntry;
import com.commerce.payment.application.port.dto.PgHistoryEntryType;
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.port.dto.PgOutcome;
import com.commerce.payment.application.port.dto.PgRefundResult;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgCallType;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

/**
 * 환불 하나를 보내는 흐름이 부르기 직전 전이·호출 기록·결과 반영을 정해진 순서로 커밋하는지 실제 DB
 * 위에서 확인한다. 커밋 경계와 낙관 락이 이 흐름의 방어라 대역으로는 재현되지 않는다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class ExecuteRefundUseCaseIntegrationTest {

	private static final int AMOUNT = 10_000;
	private static final String PG_TRANSACTION_ID = "pg-cancel-tx-1";

	@Autowired
	private ExecuteRefundUseCase executeRefundUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoSpyBean
	private PgCallLogService pgCallLogService;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private static int uniqueSuffix = 0;

	private Logger useCaseLogger;
	private ListAppender<ILoggingEvent> capturedLogs;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void captureLogs() {
		useCaseLogger = (Logger)LoggerFactory.getLogger(ExecuteRefundUseCase.class);
		capturedLogs = new ListAppender<>();
		capturedLogs.start();
		useCaseLogger.addAppender(capturedLogs);
	}

	@AfterEach
	void tearDown() {
		useCaseLogger.detachAppender(capturedLogs);
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("환불이 성공하면 결제사 취소 거래 번호가 남고 사건이 성공으로 끝난다")
	@Test
	void send_whenGatewaySucceeded_completesRefund() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.SUCCEEDED);
		Refund stored = reload(refund);
		assertThat(stored.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(stored.getPgTransactionId()).isEqualTo(PG_TRANSACTION_ID);
		// 열릴 때 이미 한도를 잡았으므로 확정이 올리는 것은 실제로 돌아간 금액뿐이다.
		Payment settled = reloadPayment(payment);
		assertThat(settled.getRefundSucceededAmount()).isEqualTo(AMOUNT);
		assertThat(settled.getRefundOpenedAmount()).isEqualTo(AMOUNT);
	}

	@DisplayName("확정이 결제 행 경합에 밀리면 예외를 밖으로 내지 않고 처리 중으로 답한다")
	@Test
	void send_whenPaymentRowContended_absorbsAndAnswersInProgress() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));
		// 확정이 결제 행을 저장하는 사이 다른 주체가 그 행을 먼저 옮긴 상황.
		willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.given(paymentRepository).saveChecked(any(Payment.class));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		// 확정과 금액 갱신이 한 트랜잭션이라 환불도 함께 되돌아간다. 돈이 어떻게 됐는지는 대사가 이력으로 확정한다.
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(reloadPayment(payment).getRefundSucceededAmount()).isZero();
	}

	@DisplayName("결제사를 부른 사실이 그때 쓴 멱등키·요청 시각·받은 결과와 함께 기록에 쌓인다")
	@Test
	void send_whenCalled_writesCallLogWithKeyAndResult() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));

		executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		List<PgCallLog> logs = pgCallLogPersistence.findAll();
		assertThat(logs).hasSize(1);
		PgCallLog log = logs.get(0);
		assertThat(log.getCallType()).isEqualTo(PgCallType.REFUND);
		assertThat(log.getPaymentId()).isEqualTo(payment.getId());
		assertThat(log.getRefundId()).isEqualTo(refund.getId());
		assertThat(log.getPgIdempotencyKey()).isEqualTo(reload(refund).getPgIdempotencyKey());
		assertThat(log.getRequestedAt()).isNotNull();
		assertThat(log.getRespondedAt()).isNotNull();
		assertThat(log.getResultCode()).isEqualTo("Success");
	}

	@DisplayName("응답을 못 받아도 환불 사건은 남고 결과 불명이 된다")
	@Test
	void send_whenNotAnswered_keepsRefundAndMarksUnknown() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.unanswered(true, "응답 없음", callRecord(PgErrorType.TIMEOUT)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		// 응답을 못 받은 호출은 응답 시각이 비어 그 사실이 기록에 남는다.
		assertThat(pgCallLogPersistence.findAll().get(0).getRespondedAt()).isNull();
	}

	@DisplayName("다시 시도할 수 있는 실패를 받으면 사건은 진행 중에 머물고 다음 호출이 새 키로 나간다")
	@Test
	void send_whenRetryableFailure_keepsStatusAndOpensNextAttempt() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.retryableFailure(true, false, "앞선 취소가 처리 중", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		Refund stored = reload(refund);
		// 앞 건이 끝나면 그대로 성공할 건이라 실패로 종결하지 않는다.
		assertThat(stored.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(stored.getAttemptSeq()).isEqualTo(2);
		assertThat(stored.getPgIdempotencyKey()).endsWith("-2");
		// 돈이 안 나갔으므로 실제로 돌아간 금액은 그대로이고, 그 몫은 한도를 계속 잡는다.
		Payment stillOpen = reloadPayment(payment);
		assertThat(stillOpen.getRefundSucceededAmount()).isZero();
		assertThat(stillOpen.getRefundOpenedAmount()).isEqualTo(AMOUNT);
	}

	@DisplayName("다시 시도할 수 없는 실패를 받으면 검토 코드와 함께 사람이 처리해야 하는 상태가 된다")
	@Test
	void send_whenTerminalFailure_flagsForReview() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.terminalFailure(
			RefundReviewCode.CANCEL_DEADLINE_EXPIRED, "취소 기한 만료", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.MANUAL_REVIEW);
		Refund stored = reload(refund);
		assertThat(stored.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(stored.getReviewCode()).isEqualTo(RefundReviewCode.CANCEL_DEADLINE_EXPIRED);
		// 사람이 이어받아 멈춘 몫이다. 돈은 안 나갔는데 그 금액은 한도를 계속 잡고 있다.
		Payment stuck = reloadPayment(payment);
		assertThat(stuck.getRefundSucceededAmount()).isZero();
		assertThat(stuck.getRefundOpenedAmount()).isEqualTo(AMOUNT);
	}

	@DisplayName("부르기 전과 부른 뒤가 상태로 갈리고, 한 번도 안 부른 건은 시도 번호가 0이다")
	@Test
	void send_whenFirstDispatch_movesFromReadyAndRaisesAttemptSeq() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(refund.getAttemptSeq()).isZero();
		givenRefundResult(PgRefundResult.unanswered(true, "응답 없음", callRecord(PgErrorType.TIMEOUT)));

		executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		Refund stored = reload(refund);
		assertThat(stored.getAttemptSeq()).isEqualTo(1);
		assertThat(stored.getLastRequestedAt()).isNotNull();
		// 한 번도 안 부른 건은 이력을 읽지 않고 바로 나간다.
		then(paymentGatewayPort).should(never()).readHistory(any(), any(), any());
	}

	@DisplayName("보낼 차례가 아닌 환불은 결제사를 부르지 않는다")
	@Test
	void send_whenAlreadyInProgress_doesNotCallGateway() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		refund.markInProgress(LocalDateTime.now());
		Refund inProgress = refundPersistence.save(refund);

		RefundStatus status = executeRefundUseCase.send(payment, inProgress, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		assertThat(pgCallLogPersistence.findAll()).isEmpty();
	}

	@DisplayName("이미 나간 시도가 이력에 있으면 다시 보내지 않는다")
	@Test
	void send_whenAttemptAlreadyInHistory_doesNotResend() {
		Payment payment = savePayment();
		Refund refund = revivedRefund(payment);
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(
				List.of(refundEntry(refund.attemptKey())), "성공"));

		executeRefundUseCase.send(payment, refund, PgCallSource.BATCH);

		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.READY);
	}

	@DisplayName("이력에 그 사건의 시도가 없으면 보낸다")
	@Test
	void send_whenHistoryHasNoAttemptOfThisRefund_sends() {
		Payment payment = savePayment();
		Refund refund = revivedRefund(payment);
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(List.of(refundEntry("RF-someone-else-1")), "성공"));
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.BATCH);

		assertThat(status).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("이력 조회가 거절되면 보내지 않는다")
	@Test
	void send_whenHistoryReadRejected_doesNotSend() {
		Payment payment = savePayment();
		Refund refund = revivedRefund(payment);
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.failed(PgOutcome.RETRYABLE_FAILURE, false, "인증 거절"));

		executeRefundUseCase.send(payment, refund, PgCallSource.BATCH);

		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
	}

	@DisplayName("재시도는 새 기록 행을 만들고 앞 행은 그대로 남는다")
	@Test
	void send_whenSentTwice_writesSeparateCallLogRows() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.retryableFailure(true, false, "점검 중", callRecord(PgErrorType.NONE)));
		executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 사람이 되살린 건이 다시 보내지는 자리를 대신해, 같은 사건을 한 번 더 발송 대상으로 만든다.
		Refund revived = reload(refund);
		revived.flagForReview(RefundReviewCode.REQUEST_REJECTED, "임시");
		refundPersistence.save(revived);
		Refund readyAgain = reload(refund);
		ReflectionTestUtils.setField(readyAgain, "status", RefundStatus.READY);
		refundPersistence.save(readyAgain);
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(List.of(), "성공"));

		executeRefundUseCase.send(payment, reload(refund), PgCallSource.BATCH);

		// 한 행이 한 호출을 나타내므로 몇 번 불렀는지가 행 수로 보인다.
		assertThat(pgCallLogPersistence.findAll()).hasSize(2);
	}

	@DisplayName("호출 기록을 남기지 못하면 결제사를 부르지 않고, 환불 판정도 흔들리지 않는다")
	@Test
	void send_whenCallLogFails_doesNotCallGatewayAndKeepsRefundIntact() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		willThrow(new IllegalStateException("기록 저장 실패"))
			.given(pgCallLogService).startRefundCall(any(), any(), any(), any());

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		// 부르기 직전 전이는 이미 커밋됐고 금액도 그대로다. 그 건은 대사가 이력을 읽어 회수한다.
		Refund stored = reload(refund);
		assertThat(stored.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(stored.getAmount()).isEqualTo(AMOUNT);
		assertThat(paymentPersistence.findById(payment.getId()).orElseThrow().getRefundOpenedAmount())
			.isEqualTo(AMOUNT);
	}

	@DisplayName("호출 결과를 기록하지 못해도 환불 판정은 그대로 확정된다")
	@Test
	void send_whenResultLogFails_stillCompletesRefund() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));
		willThrow(new IllegalStateException("기록 저장 실패"))
			.given(pgCallLogService).recordResult(any(), any(), any());

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	// ── 환불 가능 금액 초과 거절을 이력으로 가른다 ───────────────

	@DisplayName("초과 거절을 받았는데 이력에 우리 시도가 완료로 있으면 성공으로 확정한다")
	@Test
	void send_whenExceededButOurAttemptSettledInHistory_completesRefund() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(exceededRejection());
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(List.of(refundEntry(refund.getRefundKey() + "-1")), "성공"));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 우리 한도 검사를 통과한 요청이 거절된 것은 우리 기록과 결제사 기록이 갈렸다는 뜻이고,
		// 이력이 그 사건을 완료로 설명하면 어긋남의 정체가 그것이다.
		assertThat(status).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("같은 결제의 다른 환불이 이력에 완료로 있어도 그 행을 건드리지 않고 사람에게 넘긴다")
	@Test
	void send_whenOnlyAnotherRefundIsInHistory_leavesThatRowAndFlagsForReview() {
		PartiallyRefunded fixture = twoRefundsOnOnePayment();
		RefundStatus otherStatusBefore = reload(fixture.earlier()).getStatus();
		givenRefundResult(exceededRejection());
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(
				List.of(refundEntry(fixture.earlier().getRefundKey() + "-1")), "성공"));

		RefundStatus status = executeRefundUseCase.send(
			fixture.payment(), fixture.current(), PgCallSource.MEMBER_REQUEST);

		// 자기가 든 환불만 바꾼다. 다른 환불은 자기 대사 주기가 이력을 읽어 확정한다.
		Refund other = reload(fixture.earlier());
		assertThat(other.getStatus()).isEqualTo(otherStatusBefore);
		assertThat(other.getPgTransactionId()).isNull();
		assertThat(reloadPayment(fixture.payment()).getRefundSucceededAmount()).isZero();

		// 우리 시도 키가 실리지 않았으므로 우리가 접수하지 않은 취소가 잔액을 가져간 것이다.
		assertThat(status).isEqualTo(RefundStatus.MANUAL_REVIEW);
		Refund flagged = reload(fixture.current());
		assertThat(flagged.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(flagged.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
	}

	@DisplayName("초과 거절이 어느 쪽으로도 설명되지 않으면 검토 코드를 채워 사람에게 넘긴다")
	@Test
	void send_whenExceededExplainedByNothing_flagsForReview() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(exceededRejection());
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.succeeded(List.of(refundEntry("RF-nobody-knows-1")), "성공"));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 우리 시도 키가 실리지 않은 항목은 우리가 모르는 환불이다. 돈이 나갔는지 모르므로 사람이 봐야 한다.
		assertThat(status).isEqualTo(RefundStatus.MANUAL_REVIEW);
		Refund flagged = reload(refund);
		assertThat(flagged.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(flagged.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
	}

	@DisplayName("초과 거절의 원인을 이력으로 가르지 못하면 사람에게 넘기지 않고 상태를 그대로 둔다")
	@Test
	void send_whenExceededAndHistoryReadRejected_leavesRefundUnsettled() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(exceededRejection());
		given(paymentGatewayPort.readHistory(any(), eq(PgHistoryScope.REFUND_ONLY), any()))
			.willReturn(PgHistoryResult.failed(PgOutcome.RETRYABLE_FAILURE, false, "인증 거절"));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 묻지 못한 것을 "설명되지 않는다"로 읽으면 설정이 틀린 순간 멀쩡한 환불이 전부 손처리 대상이 된다.
		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(reload(refund).getReviewCode()).isNull();
	}

	@DisplayName("초과 말고 다시 시도할 수 없는 실패는 이력을 읽지 않고 바로 사람에게 넘긴다")
	@Test
	void send_whenTerminalFailureIsNotAboutBalance_doesNotReadHistory() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.terminalFailure(
			RefundReviewCode.CANCEL_NOT_ALLOWED, "취소 불가", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.MANUAL_REVIEW);
		then(paymentGatewayPort).should(never()).readHistory(any(), any(), any());
	}

	// ── 금액 불변식이 깨진 결제를 만나면 ────────────────────────

	@DisplayName("금액 불변식이 깨져 확정이 거부되면 경합과 다른 수준으로 남고 결제 행이 그대로다")
	@Test
	void send_whenAmountInvariantBroken_logsItApartFromRacing() {
		Payment payment = savePayment();
		Refund refund = uncountedRefund(payment, AMOUNT, "single");
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));

		RefundStatus status = executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(status).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(reloadPayment(payment).getRefundSucceededAmount()).isZero();
		// 금액 갱신이 환불 전이와 한 트랜잭션이라 거부되면 그 환불도 미결로 남는다.
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		// 경합과 같은 수준으로 남기면 돈 기록이 깨졌다는 신호가 정상 흐름 로그에 묻히고, 여기서 삼켜져
		// 끝단에 닿지 않으므로 원인 위치는 함께 실은 stack 에만 남는다.
		assertThat(capturedLogs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getThrowableProxy()).isNotNull();
		});
	}

	// ── 대사가 이력을 읽은 뒤 그 자리에서 다시 보낸다 ────────────

	@DisplayName("다시 보낼 때 상태와 시도 번호를 그대로 두고 같은 키로 부르며 부른 시각만 갱신한다")
	@Test
	void resend_whenCalled_keepsStatusAndKeyAndStampsRequestedAt() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		refund.markInProgress(LocalDateTime.now().minusMinutes(5));
		refund.markUnknown();
		Refund unsettled = refundPersistence.save(refund);
		String keyBefore = unsettled.getPgIdempotencyKey();
		givenRefundResult(PgRefundResult.unanswered(true, "응답 없음", callRecord(PgErrorType.TIMEOUT)));

		executeRefundUseCase.resend(payment, unsettled, PgCallSource.BATCH);

		Refund resent = reload(refund);
		assertThat(resent.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(resent.getAttemptSeq()).isEqualTo(unsettled.getAttemptSeq());
		assertThat(resent.getPgIdempotencyKey()).isEqualTo(keyBefore);
		assertThat(resent.getLastRequestedAt()).isAfter(unsettled.getLastRequestedAt());
	}

	@DisplayName("다시 보내려는 사이 결과가 확정됐으면 결제사를 부르지 않는다")
	@Test
	void resend_whenRefundAlreadySettled_doesNotCallGateway() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		refund.markInProgress(LocalDateTime.now().minusMinutes(5));
		Refund calling = refundPersistence.save(refund);
		Refund settled = reload(refund);
		settled.complete(PG_TRANSACTION_ID);
		refundPersistence.save(settled);

		executeRefundUseCase.resend(payment, calling, PgCallSource.BATCH);

		then(paymentGatewayPort).should(never()).refund(any(), any(), any());
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
	}

	@DisplayName("회원 요청 흐름과 배치가 서로 다른 제한 시간으로 부른다는 사실이 호출에 실린다")
	@Test
	void send_whenCalled_passesCallSourceToGateway() {
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		givenRefundResult(PgRefundResult.succeeded(PG_TRANSACTION_ID, "성공", callRecord(PgErrorType.NONE)));

		executeRefundUseCase.send(payment, refund, PgCallSource.MEMBER_REQUEST);

		then(paymentGatewayPort).should().refund(any(), any(), eq(PgCallSource.MEMBER_REQUEST));
	}

	// ── 헬퍼 ──

	private void givenRefundResult(PgRefundResult result) {
		given(paymentGatewayPort.refund(any(), any(), any())).willReturn(result);
	}

	private PgCallRecord callRecord(PgErrorType errorType) {
		return new PgCallRecord(errorType, errorType == PgErrorType.NONE ? "Success" : null,
			errorType == PgErrorType.NONE ? 200 : null, "{}");
	}

	private PgHistoryEntry refundEntry(String refundAttemptKey) {
		return new PgHistoryEntry(PgHistoryEntryType.REFUND, true, AMOUNT, LocalDateTime.now(),
			"PK-1", refundAttemptKey, PG_TRANSACTION_ID);
	}

	private Payment savePayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			100L + suffix, 200L + suffix, PaymentPg.NAVERPAY, "PK-" + suffix, "idem-" + suffix, AMOUNT);
		payment.markInProgress("pg-payment-" + suffix, LocalDateTime.now());
		payment.succeed(AMOUNT, "pg-tx-" + suffix);
		return paymentPersistence.save(payment);
	}

	/** 환불을 만드는 관문은 결제 안에 있다. 돌려주기로 한 금액이 오른 결제도 함께 저장한다 */
	private Refund saveRefund(Payment payment) {
		Refund refund = payment.openRefund(
			Optional.empty(), AMOUNT, RefundReason.ORDER_CANCELED, "IDEM-" + uniqueSuffix);
		Refund saved = refundPersistence.save(refund);
		paymentPersistence.save(payment);
		return saved;
	}

	/**
	 * 한 결제에 환불 둘. 앞엣것은 결과를 모르는 상태이고 뒤엣것이 이번에 나간다.
	 *
	 * <p>결제를 한 번만 저장한다. 두 번 나눠 저장하면 앞 저장으로 낡아진 버전이 뒤 저장에 부딪힌다.
	 */
	private PartiallyRefunded twoRefundsOnOnePayment() {
		Payment payment = savePayment();
		int half = AMOUNT / 2;
		Refund earlier = payment.openRefund(
			Optional.empty(), half, RefundReason.ORDER_CANCELED, "IDEM-earlier-" + uniqueSuffix);
		Refund current = payment.openRefund(
			Optional.empty(), half, RefundReason.ORDER_CANCELED, "IDEM-current-" + uniqueSuffix);
		earlier.markInProgress(LocalDateTime.now().minusMinutes(5));
		earlier.markUnknown();

		Refund savedEarlier = refundPersistence.save(earlier);
		Refund savedCurrent = refundPersistence.save(current);
		return new PartiallyRefunded(paymentPersistence.save(payment), savedEarlier, savedCurrent);
	}

	private record PartiallyRefunded(Payment payment, Refund earlier, Refund current) {
	}

	/** 환불 가능 금액을 넘는다는 거절. 잔여가 0이라 "이미 취소된 결제"로 오는 답도 같은 검토 코드로 온다 */
	private PgRefundResult exceededRejection() {
		return PgRefundResult.terminalFailure(
			RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED, "취소 요청 금액이 잔여 금액을 넘음",
			callRecord(PgErrorType.NONE));
	}

	/** 사람이 되살린 건. 부를 준비 상태이면서 시도 번호가 0이 아니라 이력을 먼저 읽어야 한다 */
	private Refund revivedRefund(Payment payment) {
		Refund refund = saveRefund(payment);
		refund.markInProgress(LocalDateTime.now());
		refund.flagForReview(RefundReviewCode.REQUEST_REJECTED, "임시");
		refundPersistence.save(refund);
		Refund revived = reload(refund);
		ReflectionTestUtils.setField(revived, "status", RefundStatus.READY);
		return refundPersistence.save(revived);
	}

	/**
	 * 결제를 거치지 않고 만들어 붙인 환불. 그 금액이 돌려주기로 한 금액에 안 들어 있어 확정하려 하면
	 * 결제의 불변식 가드에 걸린다. 정상 흐름으로는 이 상태가 만들어지지 않는다.
	 */
	private Refund uncountedRefund(Payment payment, int amount, String idempotencySuffix) {
		Refund refund = Refund.open(
			payment.getId(), "RF-" + UUID.randomUUID().toString().replace("-", ""),
			RefundRequester.MEMBER, "IDEM-UNCOUNTED-" + idempotencySuffix + "-" + uniqueSuffix,
			amount, RefundReason.ORDER_CANCELED);
		return refundPersistence.save(refund);
	}

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}

	private Payment reloadPayment(Payment payment) {
		return paymentPersistence.findById(payment.getId()).orElseThrow();
	}
}
