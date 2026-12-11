package com.commerce.payment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.DuplicateRefundRequestException;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;
import com.commerce.support.TestcontainersSupport;

/**
 * 환불 요청 멱등키의 유일 범위와 통지 조회를 실제 DB로 확인한다. 찾는 범위와 제약 범위가 어긋나면
 * 조회가 못 찾은 것을 제약이 잡아 안전망이 정상 흐름에서 터지는데, 그 어긋남은 실제 제약 위에서만
 * 드러난다.
 */
@Tag("docker")
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaConfig.class, RefundRepositoryAdapter.class})
class RefundRepositoryAdapterIntegrationTest {

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@Autowired
	private RefundRepository refundRepository;

	// 결제·회원은 식별자로만 참조하고 외래 키가 없으므로 실제 행 없이 가상 식별자를 쓴다.
	private static long nextPaymentId = 9000L;
	private static long nextMemberId = 9000L;
	private static int nextRefundKeySeq = 0;

	private String newRefundKey() {
		return "RF-%032d".formatted(++nextRefundKeySeq);
	}

	private Refund openedRefund(long paymentId, RefundRequester requester, String idempotencyKey) {
		return requester == RefundRequester.MEMBER
			? memberRefund(paymentId, ++nextMemberId, idempotencyKey)
			: systemRefund(paymentId, RefundReason.ORDER_NOT_INIT);
	}

	private Refund memberRefund(long paymentId, long memberId, String idempotencyKey) {
		return Refund.open(paymentId, memberId, newRefundKey(), RefundRequester.MEMBER, idempotencyKey, 10_000,
			RefundReason.ORDER_CANCELED);
	}

	/** 시스템 환불은 요청 키 자리에 사유 값을 담는다 */
	private Refund systemRefund(long paymentId, RefundReason reason) {
		return Refund.open(paymentId, null, newRefundKey(), RefundRequester.SYSTEM, reason.name(), 10_000, reason);
	}

	@DisplayName("다른 회원이 다른 결제에 같은 취소 멱등 키를 쓰면 각각 만들어지고 회원마다 자기 환불을 찾는다")
	@Test
	void save_whenSameIdempotencyKeyOnDifferentMembers_createsBoth() {
		long firstMemberId = ++nextMemberId;
		long secondMemberId = ++nextMemberId;

		Refund first = refundRepository.save(memberRefund(++nextPaymentId, firstMemberId, "IDEM-shared"));
		Refund second = refundRepository.save(memberRefund(++nextPaymentId, secondMemberId, "IDEM-shared"));

		assertThat(first.getId()).isNotEqualTo(second.getId());
		assertThat(refundRepository.findMemberRefund(firstMemberId, "IDEM-shared")).contains(first);
		assertThat(refundRepository.findMemberRefund(secondMemberId, "IDEM-shared")).contains(second);
	}

	@DisplayName("시스템 환불은 사유 값과 같은 취소 멱등 키로 회원 환불을 찾을 때 걸리지 않는다")
	@Test
	void findMemberRefund_whenOnlySystemRefundHasKey_returnsEmpty() {
		long memberId = ++nextMemberId;
		refundRepository.save(systemRefund(++nextPaymentId, RefundReason.ORDER_NOT_INIT));

		assertThat(refundRepository.findMemberRefund(memberId, RefundReason.ORDER_NOT_INIT.name())).isEmpty();
	}

	@DisplayName("같은 회원이 다른 결제에 같은 취소 멱등 키로 회원 취소를 열면 DB 제약이 막고 도메인 예외로 옮겨진다")
	@Test
	void save_whenSameMemberReusesIdempotencyKeyOnAnotherPayment_translatesToDomainException() {
		long memberId = ++nextMemberId;
		refundRepository.save(memberRefund(++nextPaymentId, memberId, "IDEM-member"));

		// 결제 단위 제약은 결제가 달라 걸리지 않으므로, 막는 것은 회원 단위 제약이다.
		assertThatThrownBy(() -> refundRepository.save(memberRefund(++nextPaymentId, memberId, "IDEM-member")))
			.isInstanceOf(DuplicateRefundRequestException.class);
	}

	@DisplayName("같은 회원의 두 결제에 같은 사유의 시스템 환불이 생겨도 둘 다 접수된다")
	@Test
	void save_whenSameMembersPaymentsGetSystemRefundsWithSameReason_createsBoth() {
		// 시스템 환불은 회원 번호를 비우므로 어느 회원의 결제인지와 상관없이 결제 단위 제약만 받는다.
		long firstPaymentId = ++nextPaymentId;
		long secondPaymentId = ++nextPaymentId;

		Refund first = refundRepository.save(systemRefund(firstPaymentId, RefundReason.ORDER_NOT_INIT));
		Refund second = refundRepository.save(systemRefund(secondPaymentId, RefundReason.ORDER_NOT_INIT));

		assertThat(first.getId()).isNotEqualTo(second.getId());
		assertThat(first.getMemberId()).isNull();
		assertThat(second.getMemberId()).isNull();
		assertThat(refundRepository.findSystemRefundByPaymentId(firstPaymentId)).contains(first);
		assertThat(refundRepository.findSystemRefundByPaymentId(secondPaymentId)).contains(second);
	}

	@DisplayName("한 결제에 같은 사유의 시스템 환불이 두 번 들어오면 결제 단위 제약이 막고 도메인 예외로 옮겨진다")
	@Test
	void save_whenSystemRefundRepeatsOnSamePayment_translatesToDomainException() {
		long paymentId = ++nextPaymentId;
		refundRepository.save(systemRefund(paymentId, RefundReason.ORDER_NOT_INIT));

		assertThatThrownBy(() -> refundRepository.save(systemRefund(paymentId, RefundReason.ORDER_NOT_INIT)))
			.isInstanceOf(DuplicateRefundRequestException.class);
	}

	@DisplayName("같은 결제에 같은 요청자가 같은 환불 요청 멱등키를 다시 보내면 사건이 하나만 서고 도메인 예외로 옮겨진다")
	@Test
	void save_whenSameIdempotencyKeyOnSamePaymentAndRequester_translatesToDomainException() {
		long paymentId = ++nextPaymentId;
		long memberId = ++nextMemberId;
		refundRepository.save(memberRefund(paymentId, memberId, "IDEM-dup"));

		// 같은 요청이 두 번 들어온 것만 도메인 언어로 옮긴다. 회원에게 "잠시 후 다시"라고 답할 수 있는
		// 유일한 위반이라 여기서 갈라야 위쪽이 그 뜻을 알 수 있다.
		assertThatThrownBy(() -> refundRepository.save(memberRefund(paymentId, memberId, "IDEM-dup")))
			.isInstanceOf(DuplicateRefundRequestException.class);
	}

	@DisplayName("회원이 보낸 값과 시스템이 만든 값이 같은 문자열이어도 서로의 자리를 다투지 않는다")
	@Test
	void save_whenMemberAndSystemUseTheSameKeyString_createsBoth() {
		long paymentId = ++nextPaymentId;
		String sharedKey = RefundReason.ORDER_NOT_INIT.name();

		Refund memberRefund = refundRepository.save(openedRefund(paymentId, RefundRequester.MEMBER, sharedKey));
		Refund systemRefund = refundRepository.save(openedRefund(paymentId, RefundRequester.SYSTEM, sharedKey));

		assertThat(memberRefund.getId()).isNotEqualTo(systemRefund.getId());
		assertThat(refundRepository.findSystemRefundByPaymentId(paymentId)).contains(systemRefund);
	}

	@DisplayName("환불 사건 키는 전체에서 유일해 두 사건이 나눠 가질 수 없다")
	@Test
	void save_whenTwoRefundsShareTheRefundKey_violatesUniqueConstraint() {
		String duplicatedRefundKey = newRefundKey();
		refundRepository.save(Refund.open(++nextPaymentId, ++nextMemberId, duplicatedRefundKey,
			RefundRequester.MEMBER, "IDEM-key-1", 10_000, RefundReason.ORDER_CANCELED));

		assertThatThrownBy(() -> refundRepository.save(Refund.open(++nextPaymentId, ++nextMemberId,
			duplicatedRefundKey, RefundRequester.MEMBER, "IDEM-key-2", 10_000, RefundReason.ORDER_CANCELED)))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@DisplayName("두 환불이 같은 결제사 호출 멱등키를 나눠 가질 수 없다")
	@Test
	void save_whenTwoRefundsSharePgIdempotencyKey_violatesUniqueConstraint() {
		Refund first = refundRepository.save(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-pg-1"));

		// 이 값은 사건 키에서 파생되므로 실제로 겹치는 것은 새 시도인데 시도 번호를 안 올린 코드 버그일
		// 때뿐이다. 그 버그가 남으면 결제사가 다른 환불의 결과를 이 환불의 결과로 돌려준다.
		Refund colliding = openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-pg-2");
		ReflectionTestUtils.setField(colliding, "pgIdempotencyKey", first.getPgIdempotencyKey());

		assertThatThrownBy(() -> refundRepository.save(colliding))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@DisplayName("통지 대상은 사람이 처리하는 환불과 완료 알림이 남은 환불이고, 끝나지 않은 다른 환불은 오래돼도 아니다")
	@Test
	void findNotifyTargets_includesManualReviewAndPendingCompletionOnly() {
		Refund ready = refundRepository.save(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-ready"));
		Refund manualReview = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-review"), RefundStatus.MANUAL_REVIEW,
			RefundReviewCode.UNSETTLED_TOO_LONG, null, false));
		Refund pendingCompletion = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-completed"), RefundStatus.SUCCEEDED,
			RefundReviewCode.UNSETTLED_TOO_LONG, "cancel-tx-1", false));
		Refund duplicateCompletion = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-duplicate"), RefundStatus.SUCCEEDED,
			null, "cancel-tx-2", true));
		Refund plainSucceeded = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-plain"), RefundStatus.SUCCEEDED,
			null, "cancel-tx-3", false));
		Refund completionSent = withState(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-sent"),
			RefundStatus.SUCCEEDED, RefundReviewCode.UNSETTLED_TOO_LONG, "cancel-tx-4", false);
		completionSent.recordCompletionNotified(LocalDateTime.now());
		refundRepository.save(completionSent);

		List<Refund> targets = refundRepository.findNotifyTargets(LocalDateTime.now(), PageRequest.of(0, 100));

		assertThat(targets).contains(manualReview, pendingCompletion, duplicateCompletion)
			.doesNotContain(ready, plainSucceeded, completionSent);
	}

	@DisplayName("사람이 처리하는 환불은 마지막으로 알린 시각이 경계보다 앞서야 다시 대상이 되고, 완료 알림은 그 시각을 보지 않는다")
	@Test
	void findNotifyTargets_appliesIntervalToManualReviewOnly() {
		LocalDateTime notifiedAt = LocalDateTime.now().minusMinutes(5).truncatedTo(ChronoUnit.SECONDS);
		Refund manualReview = withState(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-again"),
			RefundStatus.MANUAL_REVIEW, RefundReviewCode.UNSETTLED_TOO_LONG, null, false);
		manualReview.recordNotified(notifiedAt);
		refundRepository.save(manualReview);
		Refund pendingCompletion = withState(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-done"),
			RefundStatus.SUCCEEDED, RefundReviewCode.UNSETTLED_TOO_LONG, "cancel-tx-5", false);
		pendingCompletion.recordNotified(notifiedAt);
		refundRepository.save(pendingCompletion);

		List<Refund> tooSoon = refundRepository.findNotifyTargets(notifiedAt, PageRequest.of(0, 100));
		List<Refund> dueAgain = refundRepository.findNotifyTargets(notifiedAt.plusSeconds(1), PageRequest.of(0, 100));

		assertThat(tooSoon).contains(pendingCompletion).doesNotContain(manualReview);
		assertThat(dueAgain).contains(manualReview, pendingCompletion);
	}

	@DisplayName("1시간 넘기기는 열린 시각이 경계보다 앞선 끝나지 않은 환불만 고르고 사람이 처리하는 환불은 고르지 않는다")
	@Test
	void findHandOverTargets_selectsUnsettledOpenedBeforeBoundary() {
		Refund ready = refundRepository.save(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-h1"));
		Refund unknown = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-h2"), RefundStatus.UNKNOWN, null, null, false));
		Refund manualReview = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-h3"), RefundStatus.MANUAL_REVIEW,
			RefundReviewCode.CANCEL_NOT_ALLOWED, null, false));

		// 경계와 같은 시각은 정책 단위 테스트가 본다. 여기서는 DB가 시각을 반올림해 저장해도 흔들리지 않게 1초 띄운다.
		List<Long> after = targetIds(refundRepository.findHandOverTargets(ready.getCreatedAt().plusSeconds(1)));
		List<Long> before = targetIds(refundRepository.findHandOverTargets(ready.getCreatedAt().minusSeconds(1)));

		assertThat(after).contains(ready.getId(), unknown.getId()).doesNotContain(manualReview.getId());
		assertThat(before).doesNotContain(ready.getId());
	}

	@DisplayName("넘긴 뒤 조회는 보낸 적 있는 사람이 처리하는 환불을 마지막으로 집은 때, 없으면 마지막으로 보낸 때로 고른다")
	@Test
	void findRecheckTargets_selectsSentManualReviewByBaseTime() {
		LocalDateTime base = LocalDateTime.of(2026, 12, 1, 10, 0);
		Refund sentOnly = withState(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-r1"),
			RefundStatus.MANUAL_REVIEW, RefundReviewCode.UNSETTLED_TOO_LONG, null, false);
		ReflectionTestUtils.setField(sentOnly, "lastRequestedAt", base);
		refundRepository.save(sentOnly);
		Refund rechecked = withState(openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-r2"),
			RefundStatus.MANUAL_REVIEW, RefundReviewCode.UNSETTLED_TOO_LONG, null, false);
		ReflectionTestUtils.setField(rechecked, "lastRequestedAt", base.minusHours(1));
		ReflectionTestUtils.setField(rechecked, "lastReconcileAt", base);
		refundRepository.save(rechecked);
		Refund neverSent = refundRepository.save(withState(
			openedRefund(++nextPaymentId, RefundRequester.MEMBER, "IDEM-r3"), RefundStatus.MANUAL_REVIEW,
			RefundReviewCode.UNSETTLED_TOO_LONG, null, false));

		List<Long> atBase = targetIds(refundRepository.findRecheckTargets(base));
		List<Long> afterBase = targetIds(refundRepository.findRecheckTargets(base.plusNanos(1_000)));

		assertThat(atBase).doesNotContain(sentOnly.getId(), rechecked.getId());
		assertThat(afterBase).contains(sentOnly.getId(), rechecked.getId()).doesNotContain(neverSent.getId());
	}

	/** 상태를 바꾸는 전이가 근거 값을 요구해 원하는 상태를 직접 담는다 */
	private static Refund withState(
		Refund refund,
		RefundStatus status,
		RefundReviewCode reviewCode,
		String pgTransactionId,
		boolean pgDuplicateCancel
	) {
		ReflectionTestUtils.setField(refund, "status", status);
		ReflectionTestUtils.setField(refund, "reviewCode", reviewCode);
		ReflectionTestUtils.setField(refund, "pgTransactionId", pgTransactionId);
		ReflectionTestUtils.setField(refund, "pgDuplicateCancel", pgDuplicateCancel);
		return refund;
	}

	private static List<Long> targetIds(List<RefundTarget> targets) {
		return targets.stream().map(RefundTarget::id).toList();
	}
}
