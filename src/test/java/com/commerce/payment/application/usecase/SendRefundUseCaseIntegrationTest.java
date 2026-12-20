package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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

import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgCallType;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 환불 하나를 집고 결제사 취소로 보내 답을 반영하는 흐름을 실제 DB 위에서 본다. 집기·반영이 각자 커밋되고 그 사이에
 * 결제사를 부르는지는 트랜잭션 경계를 지나야 드러난다.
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
class SendRefundUseCaseIntegrationTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;

	@Autowired
	private SendRefundUseCase sendRefundUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoSpyBean
	private PgCallLogService pgCallLogService;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway pg;
	private Logger refundServiceLogger;
	private ListAppender<ILoggingEvent> logs;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		refundServiceLogger = (Logger)LoggerFactory.getLogger(RefundService.class);
		logs = new ListAppender<>();
		logs.start();
		refundServiceLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		refundServiceLogger.detachAppender(logs);
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("보낸 취소가 성립하면 환불을 완료하고 결제 행의 돌려준 금액을 올리며 호출 기록에 결과를 채운다. 잔액 확인 값은 싣지 않는다")
	@Test
	void send_whenPgCancels_succeedsAndRecordsCall() {
		Fixture fixture = readyRefund();

		SendOutcome outcome = sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		assertThat(outcome).isEqualTo(SendOutcome.CALLED);
		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.getPgTransactionId()).isNotBlank();
		assertThat(refund.getLastRequestedAt()).isNotNull();
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(REFUND_AMOUNT);
		assertThat(pg.cancelRequests()).singleElement().satisfies(request -> {
			assertThat(request.pgPaymentKey()).isEqualTo(fixture.pgPaymentKey());
			assertThat(request.pgIdempotencyKey()).isEqualTo(refund.getRefundKey() + "-0");
			assertThat(request.amount()).isEqualTo(REFUND_AMOUNT);
			assertThat(request.refundableAmount()).isNull();
		});
		assertThat(pg.cancelSources()).containsExactly(PgCallSource.BATCH);
		assertThat(pgCallLogPersistence.findAll()).singleElement().satisfies(callLog -> {
			assertThat(callLog.getCallType()).isEqualTo(PgCallType.REFUND);
			assertThat(callLog.getRefundId()).isEqualTo(fixture.refundId());
			assertThat(callLog.getPaymentId()).isEqualTo(fixture.paymentId());
			assertThat(callLog.getPgIdempotencyKey()).isEqualTo(refund.getRefundKey() + "-0");
			assertThat(callLog.getRespondedAt()).isNotNull();
			assertThat(callLog.getErrorType()).isEqualTo(PgErrorType.NONE);
		});
	}

	@DisplayName("결제사가 취소될 수 없다고 답하면 바로 결제사 거절로 넘기고 결제사 코드와 문구, 거절이라는 답의 뜻을 남긴다")
	@Test
	void send_whenNotCancelable_handsOverWithPgCodeAndMessage() {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("EXCEED_MAX_REFUND_DUE",
			"환불 가능한 기간이 초과했습니다.", PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			false)));

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.CANCEL_DEADLINE_EXPIRED);
		assertThat(refund.getReviewDetail()).isEqualTo("EXCEED_MAX_REFUND_DUE");
		assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.PG_REJECTED);
		assertThat(refund.rejectReason()).isEqualTo("환불 가능한 기간이 초과했습니다.");
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).isEmpty();
	}

	@DisplayName("결제사가 문구 없이 취소될 수 없다고 답하면 결제사 거절로 넘기되 환불 거절 사유는 비어 있다")
	@Test
	void send_whenNotCancelableWithoutMessage_leavesRejectReasonEmpty() {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("REFUND_REJECTED",
			PgCancelAnswer.notCancelable(RefundReviewCode.PG_REFUND_REJECTED), false)));

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		Refund refund = reload(fixture);
		assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.PG_REJECTED);
		assertThat(refund.rejectReason()).isNull();
	}

	@DisplayName("결제사가 처리했다는데 이 환불의 취소 금액이 다르면 바로 완료되지 않음으로 넘기고 에러 로그를 남긴다")
	@Test
	void send_whenAmountMismatch_handsOverAndLogsError() {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelAnswered(PgCancelAnswer.amountMismatch())));

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
		assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
		assertThat(refund.rejectReason()).isNull();
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message).contains("refundId=" + fixture.refundId()));
	}

	@DisplayName("결제사 답을 받지 못하면 결과를 모르는 환불로 두고 호출 기록의 응답 시각을 비운다")
	@Test
	void send_whenNoAnswer_marksUnknownAndLeavesRespondedAtEmpty() {
		Fixture fixture = readyRefund();
		pg.answerCancel(CancelReply.lostBeforeArrival());

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		assertThat(pgCallLogPersistence.findAll()).singleElement().satisfies(callLog -> {
			assertThat(callLog.getRespondedAt()).isNull();
			assertThat(callLog.getErrorType()).isEqualTo(PgErrorType.TIMEOUT);
		});
	}

	@DisplayName("고를 때 본 값이 바뀌었으면 집지 않고 결제사를 부르지 않는다")
	@Test
	void send_whenObservedBasisStale_doesNotClaimOrCall() {
		Fixture fixture = readyRefund();
		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		SendOutcome outcome = sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		assertThat(outcome).isEqualTo(SendOutcome.NOT_CLAIMED);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCallLogPersistence.findAll()).hasSize(1);
	}

	@DisplayName("열린 지 55분이 지난 환불은 집지 않고 결제사를 부르지 않는다")
	@Test
	void send_whenSendStopped_doesNotClaim() {
		Fixture fixture = readyRefund();
		refundPersistence.moveCreatedAt(fixture.refundId(), LocalDateTime.now().minusMinutes(56));

		SendOutcome outcome = sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		assertThat(outcome).isEqualTo(SendOutcome.NOT_CLAIMED);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(pg.cancelCalls()).isZero();
	}

	@DisplayName("호출 기록 행을 만들지 못하면 결제사를 부르지 않고 집은 상태로 남겨 대사에 맡긴다")
	@Test
	void send_whenCallLogFails_doesNotCallPg() {
		Fixture fixture = readyRefund();
		willThrow(new IllegalStateException("기록 실패"))
			.given(pgCallLogService).startRefundCall(anyLong(), anyLong(), anyString(), any());

		SendOutcome outcome = sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		assertThat(outcome).isEqualTo(SendOutcome.NOT_CALLED);
		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(pg.cancelCalls()).isZero();
	}

	@DisplayName("결제 행의 돌려준 금액이 환불 금액 합을 넘게 되면 금액은 올리지 않되 환불은 완료하고 에러 로그를 남긴다")
	@Test
	void send_whenAmountRecordWouldExceed_succeedsWithoutRaisingAmountAndLogsError() {
		Fixture fixture = readyRefund(true);

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		Payment payment = paymentPersistence.findById(fixture.paymentId()).orElseThrow();
		assertThat(payment.getRefundSucceededAmount()).isEqualTo(payment.getRefundOpenedAmount());
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message)
			.contains("결제 행에 올리지 않았다", "refundId=" + fixture.refundId()));
	}

	@DisplayName("결제사에서 이 환불이 두 번 취소돼 보이면 완료하고 이중 취소 표시와 모든 거래 키를 남기며 에러 로그를 남긴다")
	@Test
	void send_whenPgCanceledTwice_succeedsWithDuplicateMarkAndLogsError() {
		Fixture fixture = readyRefund();
		Refund before = reload(fixture);
		String earlier = pg.addPgCancel(fixture.pgPaymentKey(), before.getRefundKey(), true, REFUND_AMOUNT);

		sendRefundUseCase.send(fixture.refundId(), fixture.basis(), RefundSendKey.SAME);

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(refund.isPgDuplicateCancel()).isTrue();
		assertThat(refund.getPgDuplicateDetail()).contains(earlier);
		assertThat(refund.getPgDuplicateDetail().split(",")).hasSize(2);
		assertThat(errorLogs()).anySatisfy(message -> assertThat(message)
			.contains("두 번 취소됐다", "refundId=" + fixture.refundId()));
	}

	// ── 헬퍼 ──

	private List<String> errorLogs() {
		return logs.list.stream()
			.filter(event -> event.getLevel() == Level.ERROR)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	private Fixture readyRefund() {
		return readyRefund(false);
	}

	/**
	 * 카드로 승인된 결제에 회원 취소 환불 하나를 접수한다.
	 *
	 * @param amountAlreadyRecorded 결제 행의 돌려준 금액이 이미 환불 금액 합만큼 차 있게 할지
	 */
	private Fixture readyRefund(boolean amountAlreadyRecorded) {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-send-" + suffix;
		Payment payment = Payment.start(
			1_000L + suffix, 2_000L + suffix, PaymentPg.TOSSPAYMENTS, "PK-send-" + suffix, "idem-send-" + suffix,
			APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-send-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "send-key-" + suffix);
		if (amountAlreadyRecorded) {
			ReflectionTestUtils.setField(saved, "refundSucceededAmount", saved.getRefundOpenedAmount());
		}
		paymentPersistence.save(saved);
		Refund savedRefund = refundPersistence.save(refund);
		return new Fixture(saved.getId(), savedRefund.getId(), pgPaymentKey, savedRefund);
	}

	private record Fixture(Long paymentId, Long refundId, String pgPaymentKey, Refund opened) {

		RefundBasis basis() {
			return opened.basis();
		}
	}
}
