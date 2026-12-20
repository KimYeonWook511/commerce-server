package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 운영자가 손대야 할 환불을 알리는 주기를 실제 DB 위에서 확인한다. 통지 시각을 보낸 뒤에 남기는 순서와, 한 차례에
 * 집는 수를 자를 때 무엇을 먼저 고르는지는 커밋 경계와 실제 정렬 위에서만 드러난다.
 *
 * <p>다시 알리는 간격은 운영 값(1시간)을 그대로 쓴다. 행의 시각을 과거로 옮겨 시계를 돌린 것과 같은 조건을 만든다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class
})
class NotifyRefundUseCaseIntegrationTest {

	private static final long AMOUNT = 10_000;
	private static final int BATCH_SIZE = 100;

	@Autowired
	private NotifyRefundUseCase notifyRefundUseCase;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(refundPersistence, paymentPersistence);
	}

	// ── 운영자 환불 대상 알림 ─────────────────────────────────────

	@DisplayName("결제사가 거절해 운영자 환불 대상이 된 환불을 다음 차례에 운영자 환불 안내·환불 번호·이유·환불 거절 사유로 알리고 알린 시각을 남긴다")
	@Test
	void notifyStalled_whenRejectedByPg_notifiesRetryGuidanceWithReasonAndRejectReason() {
		Payment payment = savePayment();
		Refund refund = manualReview(payment, RefundReviewCode.CANCEL_DEADLINE_EXPIRED, "환불 가능한 기간이 초과했습니다.");

		notifyRefundUseCase.notifyStalled();

		ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(payment.getOrderId()), eq(payment.getPaymentNumber()), reason.capture());
		assertThat(reason.getValue())
			.contains("관리자 화면", "운영자 환불", "환불 번호: " + refund.getId(), "이유: PG_REJECTED",
				"환불 거절 사유: 환불 가능한 기간이 초과했습니다.")
			.doesNotContain("돌려줘야", "직접", "상점관리자");
		assertThat(reload(refund).getLastNotifyAt()).isNotNull();
	}

	@DisplayName("결제사 거절 없이 운영자 환불 대상이 된 환불의 알림은 이유가 완료되지 않음이고 환불 거절 사유는 없다")
	@Test
	void notifyStalled_whenNotCompleted_notifiesWithoutRejectReason() {
		Payment payment = savePayment();
		Refund refund = manualReview(payment, RefundReviewCode.UNSETTLED_TOO_LONG);

		notifyRefundUseCase.notifyStalled();

		ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(payment.getOrderId()), eq(payment.getPaymentNumber()), reason.capture());
		assertThat(reason.getValue())
			.contains("운영자 환불", "환불 번호: " + refund.getId(), "이유: NOT_COMPLETED", "환불 거절 사유: 없음")
			.doesNotContain("돌려줘야", "상점관리자");
	}

	@DisplayName("끝나지 않은 다른 환불은 열린 지 오래돼도 알리지 않는다")
	@Test
	void notifyStalled_whenUnsettledButNotManualReview_doesNotNotify() {
		Payment payment = savePayment();
		for (RefundStatus status : List.of(RefundStatus.READY, RefundStatus.IN_PROGRESS, RefundStatus.UNKNOWN)) {
			Refund refund = openRefund(payment);
			refundPersistence.overrideStatus(refund.getId(), status);
			refundPersistence.moveCreatedAt(refund.getId(), LocalDateTime.now().minusHours(2));
		}

		notifyRefundUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
	}

	@DisplayName("운영자 환불 대상인 동안 간격이 지나기 전에는 다시 알리지 않고, 1시간이 지나면 다시 알린다")
	@Test
	void notifyStalled_whileManualReview_notifiesAgainHourly() {
		Refund refund = manualReview(savePayment(), RefundReviewCode.CANCEL_NOT_ALLOWED);
		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should(times(1)).notifyManualReviewRequired(anyLong(), anyString(), anyString());

		refundPersistence.moveLastNotifyAt(refund.getId(), LocalDateTime.now().minusMinutes(61));
		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should(times(2)).notifyManualReviewRequired(anyLong(), anyString(), anyString());
		assertThat(reload(refund).getLastNotifyAt()).isAfter(LocalDateTime.now().minusMinutes(1));
	}

	@DisplayName("통지 전송이 실패하면 알린 것으로 남기지 않아 다음 차례에 다시 알린다")
	@Test
	void notifyStalled_whenSendingFails_notifiesAgainNextRound() {
		Refund refund = manualReview(savePayment(), RefundReviewCode.UNSETTLED_TOO_LONG);
		willThrow(new IllegalStateException("전송 실패"))
			.given(notificationPort).notifyManualReviewRequired(anyLong(), anyString(), anyString());

		notifyRefundUseCase.notifyStalled();

		assertThat(reload(refund).getLastNotifyAt()).isNull();
		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should(times(2)).notifyManualReviewRequired(anyLong(), anyString(), anyString());
	}

	@DisplayName("고른 뒤 보내기 전에 다른 흐름이 한 번 취소로 완료한 환불에는 운영자 환불 대상 알림을 보내지 않고, 다음 차례에도 완료 알림을 보내지 않는다")
	@Test
	void notifyStalled_whenCompletedAfterSelection_skipsManualReviewNotice() {
		Payment payment = savePayment();
		Refund first = manualReview(payment, RefundReviewCode.UNSETTLED_TOO_LONG);
		Refund second = manualReview(payment, RefundReviewCode.UNSETTLED_TOO_LONG);
		willAnswer(invocation -> {
			// 첫 알림을 보내는 사이 다른 흐름이 둘째 환불을 결제사 취소로 완료한다.
			refundPersistence.overrideCompletedByPg(second.getId(), "cancel-tx-late", RefundReviewCode.UNSETTLED_TOO_LONG);
			return null;
		}).given(notificationPort).notifyManualReviewRequired(anyLong(), anyString(), anyString());

		notifyRefundUseCase.notifyStalled();

		ArgumentCaptor<String> reasons = ArgumentCaptor.forClass(String.class);
		then(notificationPort).should(times(1)).notifyManualReviewRequired(anyLong(), anyString(), reasons.capture());
		assertThat(reasons.getValue()).contains("환불 번호: " + first.getId());
		assertThat(reload(second).getLastNotifyAt()).isNull();

		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should(times(1)).notifyManualReviewRequired(anyLong(), anyString(), anyString());
		then(notificationPort).should(never()).notifyRefundCompleted(anyLong(), anyString(), anyString());
	}

	// ── 완료 알림 ─────────────────────────────────────────────

	@DisplayName("결제사에서 두 번 취소된 채 완료된 환불은 완료 알림을 보내고, 보낸 뒤에는 다시 보내지 않는다")
	@Test
	void notifyStalled_whenCompletedWithDuplicateCancel_sendsCompletionOnce() {
		Payment payment = savePayment();
		Refund refund = duplicateCanceled(payment, RefundReviewCode.UNSETTLED_TOO_LONG);

		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should(times(1)).notifyRefundCompleted(payment.getOrderId(),
			payment.getPaymentNumber(), refund.getRefundKey());
		then(notificationPort).should(never()).notifyManualReviewRequired(anyLong(), anyString(), anyString());
		assertThat(reload(refund).getCompletionNotifyAt()).isNotNull();
	}

	@DisplayName("운영자 환불 대상을 거쳐 한 번 취소로 완료된 환불에는 완료 알림을 보내지 않는다")
	@Test
	void notifyStalled_whenCompletedAfterManualReviewWithoutDuplicate_doesNotNotify() {
		Refund refund = completedByPg(savePayment(), RefundReviewCode.CANCEL_DEADLINE_EXPIRED);

		notifyRefundUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
		assertThat(reload(refund).getCompletionNotifyAt()).isNull();
	}

	@DisplayName("완료 알림 전송이 실패하면 남기지 않아 성공할 때까지 차례마다 다시 보낸다")
	@Test
	void notifyStalled_whenCompletionSendingFails_retriesUntilSuccess() {
		Refund refund = duplicateCanceled(savePayment(), null);
		willThrow(new IllegalStateException("전송 실패")).willThrow(new IllegalStateException("전송 실패"))
			.willAnswer(invocation -> null)
			.given(notificationPort).notifyRefundCompleted(anyLong(), anyString(), anyString());

		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();
		assertThat(reload(refund).getCompletionNotifyAt()).isNull();
		notifyRefundUseCase.notifyStalled();
		notifyRefundUseCase.notifyStalled();

		then(notificationPort).should(times(3)).notifyRefundCompleted(anyLong(), anyString(), anyString());
		assertThat(reload(refund).getCompletionNotifyAt()).isNotNull();
	}

	@DisplayName("운영자 환불 대상을 거치지 않고 한 번 취소로 바로 완료된 환불에는 완료 알림을 보내지 않는다")
	@Test
	void notifyStalled_whenCompletedWithoutReviewOrDuplicate_doesNotNotify() {
		completedByPg(savePayment(), null);

		notifyRefundUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
	}

	// ── 고르는 순서 ───────────────────────────────────────────

	@DisplayName("다시 알릴 운영자 환불 대상이 한 차례 수만큼 쌓여도, 식별자가 더 큰 알린 적 없는 환불이 그 차례에 나간다")
	@Test
	void notifyStalled_whenRenoticesFillBatch_stillNotifiesNeverNotifiedFirst() {
		Payment payment = savePayment();
		manualReviews(payment, BATCH_SIZE, LocalDateTime.now().minusHours(3));
		Refund fresh = manualReview(payment, RefundReviewCode.UNSETTLED_TOO_LONG);

		notifyRefundUseCase.notifyStalled();

		assertThat(reload(fresh).getLastNotifyAt()).isNotNull();
		then(notificationPort).should(times(BATCH_SIZE)).notifyManualReviewRequired(anyLong(), anyString(), anyString());
	}

	@DisplayName("완료 알림이 남은 환불은 마지막으로 알린 시각이 다시 알릴 운영자 환불 대상들보다 최근이어도 그 차례에 나간다")
	@Test
	void notifyStalled_whenRenoticesFillBatch_stillSendsCompletionFirst() {
		Payment payment = savePayment();
		manualReviews(payment, BATCH_SIZE, LocalDateTime.now().minusHours(3));
		Refund completed = duplicateCanceled(payment, RefundReviewCode.UNSETTLED_TOO_LONG);
		refundPersistence.moveLastNotifyAt(completed.getId(), LocalDateTime.now().minusHours(2));

		notifyRefundUseCase.notifyStalled();

		assertThat(reload(completed).getCompletionNotifyAt()).isNotNull();
	}

	@DisplayName("완료 알림이 남은 환불은 알린 적 없는 운영자 환불 대상이 한 차례 수만큼 있어도 그 차례에 나간다")
	@Test
	void notifyStalled_whenNeverNotifiedFillBatch_stillSendsCompletionFirst() {
		Payment payment = savePayment();
		manualReviews(payment, BATCH_SIZE, null);
		Refund completed = duplicateCanceled(payment, RefundReviewCode.UNSETTLED_TOO_LONG);
		refundPersistence.moveLastNotifyAt(completed.getId(), LocalDateTime.now().minusHours(2));

		notifyRefundUseCase.notifyStalled();

		assertThat(reload(completed).getCompletionNotifyAt()).isNotNull();
	}

	@DisplayName("다시 알릴 환불끼리는 마지막으로 알린 시각이 이른 것이 식별자와 상관없이 먼저 나간다")
	@Test
	void notifyStalled_amongRenotices_ordersByEarliestNotified() {
		Payment payment = savePayment();
		manualReviews(payment, BATCH_SIZE, LocalDateTime.now().minusHours(2));
		Refund oldest = manualReview(payment, RefundReviewCode.UNSETTLED_TOO_LONG);
		refundPersistence.moveLastNotifyAt(oldest.getId(), LocalDateTime.now().minusHours(5));

		notifyRefundUseCase.notifyStalled();

		assertThat(reload(oldest).getLastNotifyAt()).isAfter(LocalDateTime.now().minusMinutes(1));
	}

	// ── 헬퍼 ──

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}

	private Payment savePayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			100L + suffix, 200L + suffix, PaymentPg.TOSSPAYMENTS, "PK-" + suffix, "idem-" + suffix, AMOUNT);
		payment.markInProgress("pg-payment-" + suffix, LocalDateTime.now());
		payment.succeed(approvalOf(payment, AMOUNT, "pg-tx-" + suffix));
		return paymentPersistence.save(payment);
	}

	/**
	 * 그 결제의 환불 행. 한도와 상관없이 여러 건을 쌓으려고 결제를 거치지 않고 연다. 알림은 결제에서 주문과 결제 번호만
	 * 읽는다.
	 */
	private Refund openRefund(Payment payment) {
		String key = UUID.randomUUID().toString().replace("-", "");
		return refundPersistence.save(Refund.open(payment.getId(), payment.getMemberId(), "RF-" + key,
			RefundRequester.MEMBER, "notify-" + key, AMOUNT, RefundReason.ORDER_CANCELED));
	}

	private Refund manualReview(Payment payment, RefundReviewCode reviewCode) {
		Refund refund = openRefund(payment);
		refundPersistence.overrideManualReview(refund.getId(), reviewCode);
		return reload(refund);
	}

	private Refund manualReview(Payment payment, RefundReviewCode reviewCode, String rejectReason) {
		Refund refund = openRefund(payment);
		refundPersistence.overrideManualReview(refund.getId(), reviewCode, rejectReason);
		return reload(refund);
	}

	/** 운영자 환불 대상을 여럿 쌓는다. 마지막으로 알린 시각이 비었으면 알린 적 없는 환불이다 */
	private void manualReviews(Payment payment, int count, LocalDateTime lastNotifyAt) {
		IntStream.range(0, count).forEach(ignored -> {
			Refund refund = openRefund(payment);
			refundPersistence.overrideManualReview(refund.getId(), RefundReviewCode.UNSETTLED_TOO_LONG);
			if (lastNotifyAt != null) {
				refundPersistence.moveLastNotifyAt(refund.getId(), lastNotifyAt);
			}
		});
	}

	private Refund completedByPg(Payment payment, RefundReviewCode reviewCode) {
		Refund refund = openRefund(payment);
		refundPersistence.overrideCompletedByPg(refund.getId(), "cancel-tx-" + refund.getId(), reviewCode);
		return reload(refund);
	}

	/** 결제사에서 두 번 취소된 채 완료된 환불. 운영자 환불 대상을 거쳤으면 그 까닭이 남는다 */
	private Refund duplicateCanceled(Payment payment, RefundReviewCode reviewCode) {
		Refund refund = completedByPg(payment, reviewCode);
		refundPersistence.overridePgDuplicateCancel(refund.getId());
		return reload(refund);
	}
}
