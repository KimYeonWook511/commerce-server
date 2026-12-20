package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.usecase.SendRefundUseCase;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 결제사 답을 기다리는 동안 같은 환불이나 같은 결제의 다른 환불이 다시 집히는 겹침을 본다. 테스트용 결제사가 앞
 * 호출을 붙잡아 두 흐름이 실제로 겹친 상태를 만들고, 늦게 온 답이 옛 근거로 상태를 바꾸지 않는지를 실제 DB 위에서
 * 확인한다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class SendRefundUseCaseConcurrencyTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private SendRefundUseCase sendRefundUseCase;

	@Autowired
	private RefundService refundService;

	@Autowired
	private RefundPostProcessPolicy refundPostProcessPolicy;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway pg;
	private ExecutorService executor;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		executor = Executors.newSingleThreadExecutor();
	}

	@AfterEach
	void tearDown() {
		pg.releaseCancel();
		executor.shutdownNow();
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("앞 시도의 답을 기다리는 동안 새 키로 다시 집으면 늦게 온 앞 시도의 답은 반영되지 않는다")
	@Test
	void lateAnswerOfOldAttempt_whenNewAttemptClaimed_isNotApplied() throws Exception {
		Fixture fixture = paymentWithRefunds(1);
		Refund opened = fixture.refunds().get(0);
		pg.holdCancel();
		Future<SendOutcome> oldAttempt = executor.submit(
			() -> sendRefundUseCase.send(opened.getId(), opened.basis(), RefundSendKey.SAME));
		assertThat(pg.awaitCancelHeld()).isTrue();

		Refund renewed = claimAgain(opened, RefundSendKey.NEW);
		pg.releaseCancel();
		oldAttempt.get(WAIT_SECONDS, TimeUnit.SECONDS);

		Refund refund = reload(opened);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(refund.getAttemptSeq()).isEqualTo(1);
		assertThat(refund.basis()).isEqualTo(renewed.basis());
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount()).isZero();
	}

	@DisplayName("같은 키로 다시 집은 뒤 늦게 온 앞 집기의 답은 반영되지 않는다")
	@Test
	void lateAnswerOfEarlierClaim_whenReclaimedWithSameKey_isNotApplied() throws Exception {
		Fixture fixture = paymentWithRefunds(1);
		Refund opened = fixture.refunds().get(0);
		pg.holdCancel();
		Future<SendOutcome> earlierClaim = executor.submit(
			() -> sendRefundUseCase.send(opened.getId(), opened.basis(), RefundSendKey.SAME));
		assertThat(pg.awaitCancelHeld()).isTrue();
		LocalDateTime earlierRequestedAt = reload(opened).getLastRequestedAt();

		Refund reclaimed = claimAgain(opened, RefundSendKey.SAME);
		pg.releaseCancel();
		earlierClaim.get(WAIT_SECONDS, TimeUnit.SECONDS);

		Refund refund = reload(opened);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		assertThat(refund.getAttemptSeq()).isZero();
		assertThat(refund.getLastRequestedAt()).isEqualTo(reclaimed.getLastRequestedAt())
			.isNotEqualTo(earlierRequestedAt);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount()).isZero();
	}

	@DisplayName("같은 결제의 두 환불이 결제사에 동시에 가도 완료된 환불 금액 합이 결제사 취소 금액 합을 넘지 않는다")
	@Test
	void twoRefundsOfSamePayment_whenSentTogether_keepSucceededWithinPgCanceled() throws Exception {
		Fixture fixture = paymentWithRefunds(2);
		Refund first = fixture.refunds().get(0);
		Refund second = fixture.refunds().get(1);
		pg.holdCancel();
		Future<SendOutcome> firstSend = executor.submit(
			() -> sendRefundUseCase.send(first.getId(), first.basis(), RefundSendKey.SAME));
		assertThat(pg.awaitCancelHeld()).isTrue();

		SendOutcome secondOutcome = sendRefundUseCase.send(second.getId(), second.basis(), RefundSendKey.SAME);
		pg.releaseCancel();
		firstSend.get(WAIT_SECONDS, TimeUnit.SECONDS);

		assertThat(secondOutcome).isEqualTo(SendOutcome.CALLED);
		// 결제사는 같은 결제에 처리 중인 취소가 있어 뒤 환불을 받지 않았다.
		Refund rejected = reload(second);
		assertThat(rejected.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		assertThat(rejected.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		long succeededSum = refundPersistence.findAll().stream()
			.filter(refund -> refund.getStatus() == RefundStatus.SUCCEEDED)
			.mapToLong(Refund::getAmount)
			.sum();
		long pgCanceledSum = pg.pgCancels(fixture.pgPaymentKey()).stream()
			.filter(FakePgCancel::done).mapToLong(FakePgCancel::amount).sum();
		assertThat(succeededSum).isEqualTo(REFUND_AMOUNT).isLessThanOrEqualTo((int)pgCanceledSum);
		assertThat(paymentPersistence.findById(fixture.paymentId()).orElseThrow().getRefundSucceededAmount())
			.isEqualTo(succeededSum);
	}

	// ── 헬퍼 ──

	/**
	 * 답을 기다리는 환불을 환불 대사처럼 보낸 뒤 유예가 지난 것으로 집어 결과를 모름으로 바꾸고, 그 근거로 다시
	 * 보내려고 집는다.
	 */
	private Refund claimAgain(Refund opened, RefundSendKey key) {
		Refund inFlight = reload(opened);
		LocalDateTime afterGrace = inFlight.getLastRequestedAt().plusSeconds(91);
		RefundBasis picked = inFlight.claimForReconcile(inFlight.basis(), afterGrace, refundPostProcessPolicy)
			.orElseThrow();
		refundPersistence.save(inFlight);

		Optional<Refund> claimed = refundService.claimForSend(opened.getId(), picked, key, afterGrace);
		assertThat(claimed).isPresent();
		return claimed.get();
	}

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}

	/** 카드로 승인된 결제에 회원 취소 환불을 주어진 수만큼 접수한다 */
	private Fixture paymentWithRefunds(int refundCount) {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-send-race-" + suffix;
		Payment payment = Payment.start(3_000L + suffix, 4_000L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-send-race-" + suffix, "idem-send-race-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-send-race-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		List<Refund> refunds = new ArrayList<>();
		for (int i = 0; i < refundCount; i++) {
			refunds.add(saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
				RefundReason.ORDER_CANCELED, "send-race-" + suffix + "-" + i));
		}
		paymentPersistence.save(saved);
		List<Refund> savedRefunds = refunds.stream().map(refundPersistence::save).toList();
		return new Fixture(saved.getId(), pgPaymentKey, savedRefunds);
	}

	private record Fixture(Long paymentId, String pgPaymentKey, List<Refund> refunds) {
	}
}
