package com.commerce.payment.infrastructure.persistence;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.exception.DuplicatePaymentAttemptException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.ReconcileTarget;
import com.commerce.support.TestcontainersSupport;

import jakarta.persistence.EntityManager;

/**
 * 새 결제 테이블의 유일 제약과 배치 조회를 실제 DB로 확인한다. 활성 슬롯과 대사 대상 조회는 인덱스와
 * 유일 제약 위에 서 있어 대역으로는 거동이 재현되지 않는다.
 */
@Tag("docker")
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaConfig.class, PaymentRepositoryAdapter.class})
class PaymentRepositoryAdapterIntegrationTest {

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@Autowired
	private PaymentRepository paymentRepository;

	@Autowired
	private EntityManager entityManager;

	private static final Long MEMBER_ID = 900L;
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	// 주문·회원은 식별자로만 참조하고 외래 키가 없으므로 실제 행 없이 가상 식별자를 쓴다.
	private static long nextOrderId = 9000L;

	private Payment startedPayment(long orderId, String suffix) {
		return Payment.start(orderId, MEMBER_ID, PaymentPg.TOSSPAYMENTS, "PK-" + suffix, "IDEM-" + suffix, 10_000);
	}

	@DisplayName("한 주문에 활성 슬롯을 쥔 결제가 둘일 수 없다")
	@Test
	void save_whenAnotherPaymentHoldsActiveSlot_translatesToDomainException() {
		long orderId = ++nextOrderId;
		paymentRepository.save(startedPayment(orderId, "dup-1"));

		// 같은 자리를 다른 요청이 먼저 잡았다는 뜻이라 회원이 할 일이 있다. 그것만 도메인 언어로 옮긴다.
		assertThatThrownBy(() -> paymentRepository.save(startedPayment(orderId, "dup-2")))
			.isInstanceOf(DuplicatePaymentAttemptException.class);
	}

	@DisplayName("앞 결제의 슬롯을 먼저 비워 저장하면 같은 트랜잭션에서 새 결제가 그 자리를 잡는다")
	@Test
	void saveChecked_whenReleasingSlotBeforeInsert_letsNextPaymentTakeIt() {
		long orderId = ++nextOrderId;
		Payment previous = paymentRepository.save(startedPayment(orderId, "slot-1"));

		previous.expire(PaymentCloseCode.SUPERSEDED);
		paymentRepository.saveChecked(previous);
		Payment next = paymentRepository.save(startedPayment(orderId, "slot-2"));

		assertThat(previous.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(previous.getActiveOrderKey()).isNull();
		assertThat(next.getActiveOrderKey()).isEqualTo(orderId);
		assertThat(paymentRepository.findActiveByOrderId(orderId)).contains(next);
	}

	@DisplayName("같은 회원이 같은 결제 시작 멱등키를 두 번 보내면 결제가 하나만 선다")
	@Test
	void save_whenSameMemberSendsSameIdempotencyKey_translatesToDomainException() {
		Payment first = Payment.start(++nextOrderId, MEMBER_ID, PaymentPg.TOSSPAYMENTS, "PK-idem-1", "IDEM-same", 10_000);
		Payment second = Payment.start(++nextOrderId, MEMBER_ID, PaymentPg.TOSSPAYMENTS, "PK-idem-2", "IDEM-same", 10_000);
		paymentRepository.save(first);

		assertThatThrownBy(() -> paymentRepository.save(second))
			.isInstanceOf(DuplicatePaymentAttemptException.class);
	}

	@DisplayName("결제 번호로 찾을 때 회원이 다르면 없는 것으로 답한다")
	@Test
	void findByPaymentNumberAndMemberId_whenMemberDiffers_returnsEmpty() {
		long orderId = ++nextOrderId;
		paymentRepository.save(startedPayment(orderId, "owner"));

		assertThat(paymentRepository.findByPaymentNumberAndMemberId("PK-owner", MEMBER_ID)).isPresent();
		assertThat(paymentRepository.findByPaymentNumberAndMemberId("PK-owner", MEMBER_ID + 1)).isEmpty();
	}

	@DisplayName("드러난 승인의 결제 번호로는 회원 없이 남의 결제도 찾는다")
	@Test
	void findByPaymentNumber_whenRevealedByApproval_findsPaymentOfAnotherMember() {
		long orderId = ++nextOrderId;
		paymentRepository.save(startedPayment(orderId, "revealed"));

		assertThat(paymentRepository.findByPaymentNumber("PK-revealed")).isPresent();
	}

	@DisplayName("int 상한을 넘는 결제 금액·승인 금액·돌려주기로 한 금액·돌려준 금액과 환불 금액이 잘리지 않고 저장되고 그대로 읽힌다")
	@Test
	void save_whenAmountsExceedInt_keepsThemWhole() {
		long large = 2_970_000_000L;
		Payment payment = Payment.start(++nextOrderId, MEMBER_ID, PaymentPg.TOSSPAYMENTS, "PK-large", "IDEM-large", large);
		payment.markInProgress("tgen_large", NOW);
		payment.succeed(approvalOf(payment, large, "tx-large"));
		Payment saved = paymentRepository.save(payment);
		Refund refund = saved.openRefund(Optional.empty(), MEMBER_ID, large, RefundReason.ORDER_CANCELED, "IDEM-refund");
		entityManager.persist(refund);
		ReflectionTestUtils.setField(saved, "refundSucceededAmount", large);
		paymentRepository.saveChecked(saved);
		entityManager.flush();
		entityManager.clear();

		Payment reloaded = paymentRepository.findById(saved.getId()).orElseThrow();
		Refund reloadedRefund = entityManager.find(Refund.class, refund.getId());

		assertThat(reloaded.getAmount()).isEqualTo(large);
		assertThat(reloaded.getApprovedAmount()).isEqualTo(large);
		assertThat(reloaded.getRefundOpenedAmount()).isEqualTo(large);
		assertThat(reloaded.getRefundSucceededAmount()).isEqualTo(large);
		assertThat(reloadedRefund.getAmount()).isEqualTo(large);
	}

	@DisplayName("64자 결제 번호와 200자 결제 키로 다른 번호의 승인이 드러난 실패가 잘리지 않고 저장된다")
	@Test
	void saveChecked_whenRevealedOtherWithLongestValues_keepsThemWhole() {
		String paymentNumber = "N".repeat(64);
		String sentKey = "s".repeat(200);
		String revealedNumber = "O".repeat(64);
		String revealedKey = "r".repeat(200);
		Payment payment = Payment.start(++nextOrderId, MEMBER_ID, PaymentPg.TOSSPAYMENTS, paymentNumber,
			"IDEM-long-other", 10_000);
		payment.markInProgress(sentKey, NOW);
		Payment saved = paymentRepository.save(payment);
		saved.failByRevealedOther(PgApproval.of(revealedNumber, revealedKey, 10_000L, PgMethod.CARD, "tx-1"));
		paymentRepository.saveChecked(saved);
		String closeDetail = saved.getCloseDetail();
		entityManager.clear();

		Payment reloaded = paymentRepository.findById(saved.getId()).orElseThrow();
		assertThat(reloaded.getPaymentNumber()).isEqualTo(paymentNumber);
		assertThat(reloaded.getPgPaymentKey()).isEqualTo(sentKey);
		assertThat(reloaded.getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
		assertThat(reloaded.getCloseDetail()).isEqualTo(closeDetail).contains(revealedNumber, revealedKey);
	}

	@DisplayName("510자 결제사 문구가 다시 확인한 답의 실패와 바로 실패에서 거절 사유로 잘리지 않고 저장된다")
	@Test
	void saveChecked_whenFailedWithLongestMessage_keepsReasonWhole() {
		String message = "가".repeat(510);
		String closeDetail = "c".repeat(1000);
		Payment byLookup = startedPayment(++nextOrderId, "long-lookup");
		byLookup.markInProgress("pg-long-lookup", NOW);
		byLookup = paymentRepository.save(byLookup);
		byLookup.failByLookup(PaymentCloseCode.PG_DECLINED,
			PgLookupAnswer.notApprovable(byLookup.getPaymentNumber(), 10_000L, message), closeDetail);
		paymentRepository.saveChecked(byLookup);
		Payment declined = startedPayment(++nextOrderId, "long-decline");
		declined.markInProgress("pg-long-decline", NOW);
		declined = paymentRepository.save(declined);
		declined.decline(message);
		paymentRepository.saveChecked(declined);
		entityManager.clear();

		Payment reloadedByLookup = paymentRepository.findById(byLookup.getId()).orElseThrow();
		assertThat(reloadedByLookup.getFailureReason()).isEqualTo(message);
		assertThat(reloadedByLookup.getCloseDetail()).isEqualTo(closeDetail);
		assertThat(paymentRepository.findById(declined.getId()).orElseThrow().getFailureReason()).isEqualTo(message);
	}

	@DisplayName("판단할 수 없는 승인 답이 담은 이유 없는 거절 여부와 거절 사유가 저장된다")
	@Test
	void saveChecked_whenMarkedUnknown_keepsAnswerFlags() {
		Payment payment = startedPayment(++nextOrderId, "unknown-flags");
		payment.markInProgress("pg-unknown-flags", NOW);
		payment = paymentRepository.save(payment);
		payment.markUnknown(true, "일시적인 오류입니다");
		paymentRepository.saveChecked(payment);
		entityManager.clear();

		Payment reloaded = paymentRepository.findById(payment.getId()).orElseThrow();
		assertThat(reloaded.isRejectedWithoutReason()).isTrue();
		assertThat(reloaded.getFailureReason()).isEqualTo("일시적인 오류입니다");
		assertThat(reloaded.getApprovalRequestedAt()).isEqualTo(NOW);
	}

	@DisplayName("결과 불명 결제가 있는 주문을 알아본다")
	@Test
	void existsUnknownByOrderId_whenPaymentResultIsUnknown_returnsTrue() {
		long orderId = ++nextOrderId;
		Payment payment = startedPayment(orderId, "unknown");
		payment.markInProgress("pg-unknown", NOW);
		payment.markUnknown(false, null);
		paymentRepository.save(payment);

		assertThat(paymentRepository.existsUnknownByOrderId(orderId)).isTrue();
		assertThat(paymentRepository.existsUnknownByOrderId(orderId + 1)).isFalse();
	}

	@DisplayName("그 회원의 주문에서 성공한 결제를 찾는다")
	@Test
	void findSucceededByMemberIdAndOrderId_whenPaymentSucceeded_returnsIt() {
		long orderId = ++nextOrderId;
		Payment payment = startedPayment(orderId, "succeeded");
		payment.markInProgress("pg-succeeded", NOW);
		payment.succeed(approvalOf(payment, 10_000, "pg-tx-1"));
		paymentRepository.save(payment);

		assertThat(paymentRepository.findSucceededByMemberIdAndOrderId(MEMBER_ID, orderId)).isPresent();
		assertThat(paymentRepository.findSucceededByMemberIdAndOrderId(MEMBER_ID + 1, orderId)).isEmpty();
	}

	@DisplayName("대사 대상은 상태와 회차와 마지막으로 집은 시각으로 좁혀진다")
	@Test
	void findUnknownReconcileTargets_narrowsByReconcileCountAndPickedAt() {
		Payment firstRound = startedPayment(++nextOrderId, "rec-1");
		firstRound.markInProgress("pg-rec-1", NOW);
		firstRound.markUnknown(false, null);
		paymentRepository.save(firstRound);

		Payment secondRound = startedPayment(++nextOrderId, "rec-2");
		secondRound.markInProgress("pg-rec-2", NOW);
		secondRound.markUnknown(false, null);
		secondRound.recordReconciled(0, NOW);
		paymentRepository.save(secondRound);

		List<ReconcileTarget> zeroRound = paymentRepository.findUnknownReconcileTargets(
			0, 0, NOW.plusMinutes(1));
		List<ReconcileTarget> firstRoundTargets = paymentRepository.findUnknownReconcileTargets(
			1, 1, NOW.plusMinutes(1));

		assertThat(idsOf(zeroRound)).contains(firstRound.getId()).doesNotContain(secondRound.getId());
		assertThat(idsOf(firstRoundTargets)).contains(secondRound.getId()).doesNotContain(firstRound.getId());
	}

	@DisplayName("마지막 회차 조회는 그 이상을 전부 받아 회수가 멈추지 않는다")
	@Test
	void findUnknownReconcileTargets_whenLastStage_includesHigherCounts() {
		Payment payment = startedPayment(++nextOrderId, "rec-last");
		payment.markInProgress("pg-rec-last", NOW);
		payment.markUnknown(false, null);
		payment.recordReconciled(0, NOW);
		payment.recordReconciled(1, NOW);
		payment.recordReconciled(2, NOW);
		paymentRepository.save(payment);

		List<ReconcileTarget> targets = paymentRepository.findUnknownReconcileTargets(
			2, Integer.MAX_VALUE, NOW.plusMinutes(1));

		assertThat(idsOf(targets)).contains(payment.getId());
	}

	@DisplayName("승인을 부른 지 대사 유예가 지난 건만 대사 대상이 된다")
	@Test
	void findInProgressReconcileTargets_skipsRecentlyRequested() {
		Payment payment = startedPayment(++nextOrderId, "rec-grace");
		payment.markInProgress("pg-rec-grace", NOW);
		paymentRepository.save(payment);

		List<ReconcileTarget> beforeGrace = paymentRepository.findInProgressReconcileTargets(
			NOW, 0, 0, NOW.plusMinutes(1));
		List<ReconcileTarget> afterGrace = paymentRepository.findInProgressReconcileTargets(
			NOW.plusMinutes(1), 0, 0, NOW.plusMinutes(1));

		assertThat(idsOf(beforeGrace)).doesNotContain(payment.getId());
		assertThat(idsOf(afterGrace)).contains(payment.getId());
	}

	@DisplayName("통지 대상은 알린 지 반복 간격이 지난 건만 다시 고른다")
	@Test
	void findNotifyTargets_skipsRecentlyNotified() {
		Payment payment = startedPayment(++nextOrderId, "notify");
		payment.markInProgress("pg-notify", NOW);
		payment.markUnknown(false, null);
		payment.recordNotified(NOW.plusHours(1));
		paymentRepository.save(payment);

		List<Payment> tooSoon = paymentRepository.findNotifyTargets(
			LocalDateTime.now().plusDays(1), NOW.plusMinutes(30), PageRequest.of(0, 10));
		List<Payment> dueAgain = paymentRepository.findNotifyTargets(
			LocalDateTime.now().plusDays(1), NOW.plusHours(2), PageRequest.of(0, 10));

		assertThat(tooSoon).doesNotContain(payment);
		assertThat(dueAgain).contains(payment);
	}

	@DisplayName("통지 대상은 알린 적 없는 시도 먼저, 그다음 마지막으로 알린 시각이 이른 순, 같으면 결제 식별자 순으로 온다")
	@Test
	void findNotifyTargets_ordersNeverNotifiedFirstThenByEarliestNotified() {
		// 만든 순서(결제 식별자 순)가 기대하는 순서와 엇갈리게 둔다.
		Payment notifiedLatest = notifiedAttempt("order-latest", NOW.minusHours(1));
		Payment notifiedEarliestFirst = notifiedAttempt("order-earliest-1", NOW.minusHours(3));
		Payment notifiedEarliestSecond = notifiedAttempt("order-earliest-2", NOW.minusHours(3));
		Payment notifiedMiddle = notifiedAttempt("order-middle", NOW.minusHours(2));
		Payment neverNotified = paymentRepository.save(pendingAttempt("order-never"));

		List<Payment> targets = paymentRepository.findNotifyTargets(NOW, NOW, PageRequest.of(0, 10));

		assertThat(targets).extracting(Payment::getId).containsExactly(
			neverNotified.getId(),
			notifiedEarliestFirst.getId(),
			notifiedEarliestSecond.getId(),
			notifiedMiddle.getId(),
			notifiedLatest.getId()
		);
	}

	/** 승인을 요청한 지 오래된 확인 중 시도 */
	private Payment pendingAttempt(String suffix) {
		Payment payment = startedPayment(++nextOrderId, suffix);
		payment.markInProgress("pg-" + suffix, NOW.minusHours(5));
		payment.markUnknown(false, null);
		return payment;
	}

	private Payment notifiedAttempt(String suffix, LocalDateTime notifiedAt) {
		Payment payment = pendingAttempt(suffix);
		payment.recordNotified(notifiedAt);
		return paymentRepository.save(payment);
	}

	private static List<Long> idsOf(List<ReconcileTarget> targets) {
		return targets.stream().map(ReconcileTarget::id).toList();
	}
}
