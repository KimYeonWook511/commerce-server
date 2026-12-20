package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicReference;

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

import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 발송 배치가 고르는 시간 경계와 인증 실패 때 그 차례를 멈추는 것을 실제 DB 위에서 본다. 시계는 테스트가 정하고
 * 옮기며, 배치는 차례 간격대로 직접 부른다.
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
class DispatchRefundUseCaseIntegrationTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 1, 10, 0);

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway pg;
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();
	private final ConcurrentLinkedDeque<LocalDateTime> nextReads = new ConcurrentLinkedDeque<>();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		now.set(OPENED);
		nextReads.clear();
		willAnswer(invocation -> {
			LocalDateTime read = nextReads.poll();
			return (read != null ? read : now.get()).atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
		// 앞 테스트가 남긴 인증 실패 이어짐을 끝낸다.
		pgAuthFailureAlert.onAuthPassed();
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("열린 지 10초가 된 접수 환불은 보내지 않고, 10초가 지나면 같은 키로 보내 완료한다")
	@Test
	void dispatch_sendsReadyOnlyAfterDispatchGap() {
		Fixture fixture = readyRefund();

		now.set(OPENED.plusSeconds(10));
		dispatchRefundUseCase.dispatch();
		assertThat(pg.cancelCalls()).isZero();

		now.set(OPENED.plusSeconds(11));
		dispatchRefundUseCase.dispatch();

		Refund refund = reload(fixture);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(pg.cancelRequests()).singleElement()
			.extracting(PgCancelRequest::pgIdempotencyKey).isEqualTo(refund.getRefundKey() + "-0");
		assertThat(pg.cancelSources()).containsExactly(PgCallSource.BATCH);
		assertThat(pg.pgCancels(fixture.pgPaymentKey())).singleElement().satisfies(cancel -> {
			assertThat(cancel.done()).isTrue();
			assertThat(cancel.amount()).isEqualTo(REFUND_AMOUNT);
		});
	}

	@DisplayName("열린 지 55분이 된 접수 환불은 고르지 않고, 55분이 안 됐으면 보낸다")
	@Test
	void dispatch_skipsReadyAtSendStop() {
		Fixture stopped = readyRefund();
		Fixture beforeStop = readyRefund();
		refundPersistence.moveCreatedAt(beforeStop.refundId(), OPENED.plusSeconds(1));

		now.set(OPENED.plusMinutes(55));
		dispatchRefundUseCase.dispatch();

		assertThat(reload(stopped).getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(reload(beforeStop).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(pg.pgCancels(stopped.pgPaymentKey())).isEmpty();
	}

	@DisplayName("55분 전에 고른 접수 환불이라도 집는 순간 55분이 지났으면 집지 않고 결제사를 부르지 않는다")
	@Test
	void dispatch_whenSendStopPassesAfterSelection_doesNotClaim() {
		Fixture fixture = readyRefund();
		// 대상을 고를 때만 54분 59초를 읽고, 그 뒤 집는 순간에는 55분을 읽는다.
		nextReads.add(OPENED.plusMinutes(54).plusSeconds(59));
		now.set(OPENED.plusMinutes(55));

		dispatchRefundUseCase.dispatch();

		assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(pg.cancelCalls()).isZero();
	}

	@DisplayName("결제사가 인증 실패로 답하면 그 차례의 나머지 환불을 보내지 않고 알리며, 고친 뒤 다음 차례에 새 키로 나가 완료된다")
	@Test
	void dispatch_whenAuthFails_stopsRoundAndCompletesWithNewKeyAfterFix() {
		List<Fixture> fixtures = List.of(readyRefund(), readyRefund(), readyRefund());
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("UNAUTHORIZED_KEY",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), true)));

		now.set(OPENED.plusSeconds(11));
		dispatchRefundUseCase.dispatch();

		assertThat(pg.cancelCalls()).isEqualTo(1);
		then(notificationPort).should().notifyPgAuthFailure(eq("UNAUTHORIZED_KEY"), any());
		Refund failed = reload(fixtures.get(0));
		assertThat(failed.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(failed.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		assertThat(reload(fixtures.get(1)).getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(reload(fixtures.get(2)).getStatus()).isEqualTo(RefundStatus.READY);

		// 인증이 이어지는 동안의 다음 차례도 하나만 부르고, 1시간 안이라 다시 알리지 않는다.
		now.set(OPENED.plusSeconds(31));
		dispatchRefundUseCase.dispatch();
		assertThat(pg.cancelCalls()).isEqualTo(2);
		then(notificationPort).should(times(1)).notifyPgAuthFailure(any(), any());

		pg.answerCancel(CancelReply.process());
		now.set(OPENED.plusSeconds(51));
		reconcileRefundUseCase.reconcile();
		dispatchRefundUseCase.dispatch();

		for (Fixture fixture : fixtures) {
			assertThat(reload(fixture).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(pg.pgCancels(fixture.pgPaymentKey())).hasSize(1);
		}
		Refund renewed = reload(fixtures.get(0));
		assertThat(renewed.getAttemptSeq()).isEqualTo(1);
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey)
			.contains(renewed.getRefundKey() + "-0", renewed.getRefundKey() + "-1");
		then(notificationPort).should(times(1)).notifyPgAuthFailure(any(), any());
	}

	// ── 헬퍼 ──

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 카드로 승인된 결제에 회원 취소 환불 하나를 접수하고 열린 시각을 정한다 */
	private Fixture readyRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-dispatch-" + suffix;
		Payment payment = Payment.start(5_000L + suffix, 6_000L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-dispatch-" + suffix, "idem-dispatch-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-dispatch-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "dispatch-key-" + suffix);
		paymentPersistence.save(saved);
		Refund savedRefund = refundPersistence.save(refund);
		refundPersistence.moveCreatedAt(savedRefund.getId(), OPENED);
		return new Fixture(savedRefund.getId(), pgPaymentKey);
	}

	private record Fixture(Long refundId, String pgPaymentKey) {
	}
}
