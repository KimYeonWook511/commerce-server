package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

class RefundTest {

	private static final Long PAYMENT_ID = 55L;
	private static final Long MEMBER_ID = 7L;
	private static final String REFUND_KEY = "RF-0123456789abcdef0123456789abcdef";
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final LocalDateTime OPENED_AT = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final Duration MICRO = Duration.ofNanos(1_000);
	private static final RefundPostProcessPolicy POLICY = new RefundPostProcessPolicy(
		List.of(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(5),
			Duration.ofMinutes(10)),
		Duration.ofHours(1), 500);

	private Refund readyRefund() {
		return Refund.open(PAYMENT_ID, MEMBER_ID, REFUND_KEY, RefundRequester.MEMBER, "IDEM-1", 10_000,
			RefundReason.ORDER_CANCELED);
	}

	@DisplayName("환불 사건을 열면 아직 안 보낸 상태가 된다")
	@Test
	void open_whenCalled_createsReadyRefundWithoutAttempt() {
		Refund refund = readyRefund();

		assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(refund.getPaymentId()).isEqualTo(PAYMENT_ID);
		assertThat(refund.getAmount()).isEqualTo(10_000);
		assertThat(refund.getReason()).isEqualTo(RefundReason.ORDER_CANCELED);
		assertThat(refund.getReconcileCount()).isZero();
		assertThat(refund.getPgIdempotencyKey()).isNotBlank();
	}

	@DisplayName("같은 요청 키로 온 요청은 금액과 사유가 모두 같아야 앞서 만든 사건으로 받아들여진다")
	@Test
	void requireSameRequest_whenContentDiffers_throws() {
		Refund refund = readyRefund();

		refund.requireSameRequest(10_000, RefundReason.ORDER_CANCELED);

		assertThatThrownBy(() -> refund.requireSameRequest(5_000, RefundReason.ORDER_CANCELED))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_CONFLICT.getMessage());
		assertThatThrownBy(() -> refund.requireSameRequest(10_000, RefundReason.ORDER_NOT_INIT))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_CONFLICT.getMessage());
	}

	@DisplayName("환불 금액이 0 이하이면 사건을 열지 못한다")
	@Test
	void open_whenAmountIsNotPositive_throws() {
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, MEMBER_ID, REFUND_KEY, RefundRequester.MEMBER, "IDEM-1", 0,
			RefundReason.ORDER_CANCELED))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_AMOUNT_INVALID.getMessage());
	}

	@DisplayName("요청 멱등키는 요청자를 가리지 않고 있어야 한다 — 비면 DB가 중복을 막지 못한다")
	@Test
	void open_whenIdempotencyKeyIsBlank_throwsForEveryRequester() {
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, MEMBER_ID, REFUND_KEY, RefundRequester.MEMBER, " ", 10_000,
			RefundReason.ORDER_CANCELED))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_REQUIRED.getMessage());

		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, null, REFUND_KEY, RefundRequester.SYSTEM, null, 10_000,
			RefundReason.ORDER_NOT_INIT))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_REQUIRED.getMessage());
	}

	@DisplayName("사유는 정해진 값으로만 기록되고 회원 취소와 승인 반려가 그 값으로 구분된다")
	@Test
	void open_whenCreatedByEitherPath_recordsPredefinedReason() {
		Refund memberRefund = readyRefund();
		Refund rejectionRefund = Refund.open(PAYMENT_ID, null, "RF-ffffffffffffffffffffffffffffffff",
			RefundRequester.SYSTEM, RefundReason.ORDER_NOT_INIT.name(), 10_000,
			RefundReason.ORDER_NOT_INIT);

		assertThat(memberRefund.getReason()).isEqualTo(RefundReason.ORDER_CANCELED);
		assertThat(memberRefund.getRequester()).isEqualTo(RefundRequester.MEMBER);
		assertThat(rejectionRefund.getReason()).isEqualTo(RefundReason.ORDER_NOT_INIT);
		assertThat(rejectionRefund.getRequester()).isEqualTo(RefundRequester.SYSTEM);
	}

	@DisplayName("회원 취소 환불은 회원 번호를 남기고 시스템 환불은 비운다")
	@Test
	void open_whenEitherRequester_keepsMemberIdOnlyForMember() {
		Refund memberRefund = readyRefund();
		Refund systemRefund = Refund.open(PAYMENT_ID, null, REFUND_KEY, RefundRequester.SYSTEM,
			RefundReason.ORDER_NOT_INIT.name(), 10_000, RefundReason.ORDER_NOT_INIT);

		assertThat(memberRefund.getMemberId()).isEqualTo(MEMBER_ID);
		assertThat(systemRefund.getMemberId()).isNull();
	}

	@DisplayName("회원 번호가 없는 회원 취소 환불과 회원 번호가 있는 시스템 환불은 열지 못한다")
	@Test
	void open_whenMemberIdDoesNotMatchRequester_throws() {
		// 회원 취소에 회원 번호가 없으면 같은 회원 안의 취소 멱등 키 중복을 DB가 막지 못하고, 시스템 환불에
		// 회원 번호가 있으면 같은 회원의 다른 결제에 같은 사유의 시스템 환불이 서로를 막는다.
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, null, REFUND_KEY, RefundRequester.MEMBER, "IDEM-1",
			10_000, RefundReason.ORDER_CANCELED))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, MEMBER_ID, REFUND_KEY, RefundRequester.SYSTEM,
			RefundReason.ORDER_NOT_INIT.name(), 10_000, RefundReason.ORDER_NOT_INIT))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("환불 키가 RF- 뒤 32자가 아니면 열지 못한다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"RF-0123456789abcdef0123456789abcde",
		"RF-0123456789abcdef0123456789abcdef0",
		"RX-0123456789abcdef0123456789abcdef"
	})
	void open_whenRefundKeyIsMalformed_throws(String refundKey) {
		// 결제사 취소 내역에서 이 환불의 취소를 환불 키 앞부분으로 가르므로, 길이가 다른 키가 섞이면 한 키가
		// 다른 키의 앞부분이 되어 남의 취소를 이 환불의 것으로 본다.
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, MEMBER_ID, refundKey, RefundRequester.MEMBER, "IDEM-1",
			10_000, RefundReason.ORDER_CANCELED))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("통지를 보낸 뒤 알린 시각이 남는다")
	@Test
	void recordNotified_whenCalled_stampsNotifiedAt() {
		Refund refund = readyRefund();

		refund.recordNotified(NOW.plusHours(1));

		assertThat(refund.getLastNotifyAt()).isEqualTo(NOW.plusHours(1));
	}

	/** 저장된 환불처럼 열린 시각이 있어야 55분·1시간 경계를 볼 수 있다 */
	private Refund openedRefund() {
		Refund refund = readyRefund();
		ReflectionTestUtils.setField(refund, "createdAt", OPENED_AT);
		return refund;
	}

	private Refund inProgressRefund(LocalDateTime sentAt) {
		Refund refund = openedRefund();
		refund.claimForSend(refund.basis(), RefundSendKey.SAME, sentAt, POLICY).orElseThrow();
		return refund;
	}

	private Refund unknownRefund(RefundPendingAnswer pendingAnswer) {
		Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
		refund.markUnknown(refund.basis(), pendingAnswer);
		return refund;
	}

	private Refund manualReviewRefund() {
		Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
		refund.reviewByAnswer(refund.basis(), RefundReviewCode.PG_REFUND_REJECTED, "REFUND_REJECTED", null);
		return refund;
	}

	/** 운영자 환불이 집고 그 근거를 돌려준다. 운영자 환불 대상은 운영자 환불이 집은 동안에만 완료된다 */
	private static RefundBasis claimedForRetry(Refund refund) {
		return refund.claimRetry(OPENED_AT.plusHours(2), POLICY).basis();
	}

	private Refund succeededRefund() {
		Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
		refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), refund.basis(), RefundStatus.IN_PROGRESS);
		return refund;
	}

	private Refund refundIn(RefundStatus status) {
		return switch (status) {
			case READY -> openedRefund();
			case IN_PROGRESS -> inProgressRefund(OPENED_AT.plusSeconds(1));
			case UNKNOWN -> unknownRefund(RefundPendingAnswer.NO_ANSWER);
			case SUCCEEDED -> succeededRefund();
			case MANUAL_REVIEW -> manualReviewRefund();
		};
	}

	private static PgRefundCancel cancel(String transactionKey, LocalDateTime canceledAt) {
		return new PgRefundCancel(REFUND_KEY, true, 10_000, transactionKey,
			canceledAt == null ? null : canceledAt.atOffset(ZoneOffset.ofHours(9)));
	}

	private static RefundBasis withCount(RefundBasis basis, int reconcileCount) {
		return new RefundBasis(basis.status(), basis.attemptSeq(), reconcileCount, basis.lastRequestedAt(),
			basis.retryStartedAt());
	}

	@Nested
	@DisplayName("보내기 전 집기")
	class ClaimForSend {

		@DisplayName("접수된 환불을 같은 키로 집으면 보내는 중이 되고 마지막으로 보낸 시각을 근거 값에 담는다")
		@Test
		void claimForSend_whenReady_movesToInProgressWithFirstKey() {
			Refund refund = openedRefund();
			LocalDateTime now = OPENED_AT.plusSeconds(1);

			Optional<RefundBasis> basis = refund.claimForSend(refund.basis(), RefundSendKey.SAME, now, POLICY);

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(refund.getAttemptSeq()).isZero();
			assertThat(refund.getPgIdempotencyKey()).isEqualTo(REFUND_KEY + "-0");
			assertThat(refund.getLastRequestedAt()).isEqualTo(now);
			assertThat(basis).contains(new RefundBasis(RefundStatus.IN_PROGRESS, 0, 0, now, null));
		}

		@DisplayName("접수된 환불은 새 키로 집지 않는다 — 한 번도 보내지 않아 키를 바꿀 까닭이 없다")
		@Test
		void claimForSend_whenReadyWithNewKey_doesNotClaim() {
			Refund refund = openedRefund();

			assertThat(refund.claimForSend(refund.basis(), RefundSendKey.NEW, OPENED_AT.plusSeconds(1), POLICY))
				.isEmpty();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		}

		@DisplayName("결과를 모르는 환불을 새 키로 집으면 시도 번호가 오르고 키가 바뀌며 보류한 답이 비워진다")
		@Test
		void claimForSend_whenUnknownWithNewKey_raisesAttempt() {
			Refund refund = unknownRefund(RefundPendingAnswer.REJECTED);

			Optional<RefundBasis> basis =
				refund.claimForSend(refund.basis(), RefundSendKey.NEW, OPENED_AT.plusMinutes(1), POLICY);

			assertThat(basis).isPresent();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(refund.getAttemptSeq()).isEqualTo(1);
			assertThat(refund.getPgIdempotencyKey()).isEqualTo(REFUND_KEY + "-1");
			assertThat(refund.getPendingAnswer()).isNull();
			assertThat(basis.get().attemptSeq()).isEqualTo(1);
		}

		@DisplayName("결과를 모르는 환불을 같은 키로 집으면 시도 번호와 키가 그대로다")
		@Test
		void claimForSend_whenUnknownWithSameKey_keepsAttempt() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);

			refund.claimForSend(refund.basis(), RefundSendKey.SAME, OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			assertThat(refund.getAttemptSeq()).isZero();
			assertThat(refund.getPgIdempotencyKey()).isEqualTo(REFUND_KEY + "-0");
			assertThat(refund.getLastRequestedAt()).isEqualTo(OPENED_AT.plusMinutes(1));
		}

		@DisplayName("고를 때 본 값과 지금 행이 다르면 집지 않는다 — 다른 흐름이 먼저 집었다")
		@Test
		void claimForSend_whenObservedIsStale_doesNotClaim() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);
			RefundBasis stale = withCount(refund.basis(), 1);

			assertThat(refund.claimForSend(stale, RefundSendKey.SAME, OPENED_AT.plusMinutes(1), POLICY)).isEmpty();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		}

		@DisplayName("집는 순간 열린 지 55분이 됐으면 집지 않고, 그 직전이면 집는다")
		@Test
		void claimForSend_whenAroundFiftyFiveMinutes_claimsOnlyBefore() {
			Refund before = openedRefund();
			Refund at = openedRefund();
			LocalDateTime boundary = OPENED_AT.plusMinutes(55);

			assertThat(before.claimForSend(before.basis(), RefundSendKey.SAME, boundary.minus(MICRO), POLICY))
				.isPresent();
			assertThat(at.claimForSend(at.basis(), RefundSendKey.SAME, boundary, POLICY)).isEmpty();
			assertThat(at.getStatus()).isEqualTo(RefundStatus.READY);
		}

		@DisplayName("결과를 모르는 환불도 집는 순간 55분이 됐으면 집지 않는다")
		@Test
		void claimForSend_whenUnknownAtFiftyFiveMinutes_doesNotClaim() {
			Refund refund = unknownRefund(RefundPendingAnswer.REJECTED);

			assertThat(refund.claimForSend(refund.basis(), RefundSendKey.NEW, OPENED_AT.plusMinutes(55), POLICY))
				.isEmpty();
			assertThat(refund.getAttemptSeq()).isZero();
		}

		@DisplayName("나노초가 있는 시계로 집어도 근거 값은 DB 컬럼과 같은 마이크로초라 뒤의 대조가 통과한다")
		@Test
		void claimForSend_whenClockHasNanos_truncatesToMicrosAndStillMatches() {
			Refund refund = openedRefund();
			LocalDateTime now = OPENED_AT.plusSeconds(1).withNano(123_456_789);

			RefundBasis basis = refund.claimForSend(refund.basis(), RefundSendKey.SAME, now, POLICY).orElseThrow();

			assertThat(basis.lastRequestedAt()).isEqualTo(now.withNano(123_456_000));
			// 저장했다 다시 읽은 행이 이 값을 그대로 갖는지가 대조의 전제다.
			RefundBasis reloaded = new RefundBasis(RefundStatus.IN_PROGRESS, 0, 0, now.withNano(123_456_000), null);
			assertThat(refund.markUnknown(reloaded, RefundPendingAnswer.NO_ANSWER)).isTrue();
		}

		@DisplayName("보내는 중·완료·사람이 처리인 환불은 집지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = {"IN_PROGRESS", "SUCCEEDED", "MANUAL_REVIEW"})
		void claimForSend_whenNotClaimableStatus_doesNotClaim(RefundStatus status) {
			Refund refund = refundIn(status);

			assertThat(refund.claimForSend(refund.basis(), RefundSendKey.SAME, OPENED_AT.plusMinutes(1), POLICY))
				.isEmpty();
			assertThat(refund.getStatus()).isEqualTo(status);
		}
	}

	@Nested
	@DisplayName("보낸 취소의 답 반영")
	class ApplyAnswer {

		@DisplayName("판단할 수 없는 답이면 결과를 모름이 되고 그 뜻을 남긴다")
		@Test
		void markUnknown_whenBasisMatches_holdsAnswer() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			assertThat(refund.markUnknown(refund.basis(), RefundPendingAnswer.IN_FLIGHT)).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.IN_FLIGHT);
		}

		@DisplayName("취소될 수 없다는 답이면 결제사 거절로 넘기고 까닭·결제사 코드·결제사 문구와 거절이라는 답의 뜻을 남긴다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundReviewCode.class,
			names = {"CANCEL_DEADLINE_EXPIRED", "CANCEL_NOT_ALLOWED", "PG_REFUND_REJECTED"})
		void reviewByAnswer_whenNotCancelable_recordsRejectReasonAndRejectedAnswer(RefundReviewCode reviewCode) {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			assertThat(refund.reviewByAnswer(refund.basis(), reviewCode, "EXCEED_MAX_REFUND_DUE",
				"환불 가능한 기간이 초과했습니다.")).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(reviewCode);
			assertThat(refund.getReviewDetail()).isEqualTo("EXCEED_MAX_REFUND_DUE");
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.PG_REJECTED);
			assertThat(refund.rejectReason()).isEqualTo("환불 가능한 기간이 초과했습니다.");
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		}

		@DisplayName("결제사가 문구 없이 취소될 수 없다고 답하면 결제사 거절이지만 환불 거절 사유는 비어 있다")
		@ParameterizedTest(name = "[{index}] message={0}")
		@NullSource
		@ValueSource(strings = {"", "  "})
		void reviewByAnswer_whenNotCancelableWithoutMessage_leavesRejectReasonEmpty(String pgMessage) {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			refund.reviewByAnswer(refund.basis(), RefundReviewCode.PG_REFUND_REJECTED, "REFUND_REJECTED", pgMessage);

			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.PG_REJECTED);
			assertThat(refund.rejectReason()).isNull();
		}

		@DisplayName("결제사 문구가 255자를 넘으면 255자에서 잘라 남긴다")
		@Test
		void reviewByAnswer_whenMessageIsLong_truncatesTo255() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			String longMessage = "가".repeat(255) + "나머지";

			refund.reviewByAnswer(refund.basis(), RefundReviewCode.CANCEL_NOT_ALLOWED, "NOT_SUPPORTED_REFUND",
				longMessage);

			assertThat(refund.rejectReason()).isEqualTo("가".repeat(255));
		}

		@DisplayName("금액이 다른 표시 취소의 답이면 완료되지 않음으로 넘기고 결제사 문구가 있어도 환불 거절 사유는 비운다")
		@Test
		void reviewByAnswer_whenAmountMismatch_isNotCompletedWithAnswerMismatch() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			assertThat(refund.reviewByAnswer(refund.basis(), RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH, null,
				"무시할 문구")).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
		}

		@DisplayName("결제사 취소 답으로 갈 수 없는 까닭으로 넘기려 하면 부르는 쪽의 결함이라 던진다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundReviewCode.class, names = {"CANCEL_DEADLINE_EXPIRED", "CANCEL_NOT_ALLOWED",
			"PG_REFUND_REJECTED", "PG_CANCEL_AMOUNT_MISMATCH"}, mode = EnumSource.Mode.EXCLUDE)
		void reviewByAnswer_whenCodeIsNotFromAnswer_throws(RefundReviewCode reviewCode) {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			assertThatThrownBy(() -> refund.reviewByAnswer(refund.basis(), reviewCode, null, null))
				.isInstanceOf(IllegalArgumentException.class);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		}

		@DisplayName("근거의 운영자 환불 시작 시각이 지금 행과 다르면 답을 반영하지 않는다")
		@Test
		void markUnknown_whenRetryStartedAtDiffers_doesNothing() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			RefundBasis basis = refund.basis();
			RefundBasis otherRetry = new RefundBasis(basis.status(), basis.attemptSeq(), basis.reconcileCount(),
				basis.lastRequestedAt(), OPENED_AT.plusSeconds(2));

			assertThat(refund.markUnknown(otherRetry, RefundPendingAnswer.NO_ANSWER)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
		}

		@DisplayName("같은 키로 다시 집은 뒤 늦게 온 앞 집기의 답은 반영하지 않는다")
		@Test
		void markUnknown_whenReclaimedWithSameKey_ignoresLateAnswerOfEarlierClaim() {
			Refund refund = openedRefund();
			RefundBasis first = refund.claimForSend(refund.basis(), RefundSendKey.SAME, OPENED_AT.plusSeconds(1), POLICY)
				.orElseThrow();
			RefundBasis picked = refund.claimForReconcile(first, OPENED_AT.plusSeconds(100), POLICY).orElseThrow();
			RefundBasis second = refund.claimForSend(picked, RefundSendKey.SAME, OPENED_AT.plusSeconds(101), POLICY)
				.orElseThrow();

			assertThat(refund.markUnknown(first, RefundPendingAnswer.NO_ANSWER)).isFalse();
			assertThat(refund.reviewByAnswer(first, RefundReviewCode.PG_REFUND_REJECTED, "REFUND_REJECTED", null))
				.isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(refund.markUnknown(second, RefundPendingAnswer.NO_ANSWER)).isTrue();
		}

		@DisplayName("늦게 온 옛 시도의 답은 새 시도를 덮지 않는다")
		@Test
		void markUnknown_whenAnswerOfOlderAttempt_isIgnored() {
			Refund refund = openedRefund();
			RefundBasis first = refund.claimForSend(refund.basis(), RefundSendKey.SAME, OPENED_AT.plusSeconds(1), POLICY)
				.orElseThrow();
			refund.markUnknown(first, RefundPendingAnswer.REJECTED);
			RefundBasis second = refund.claimForSend(refund.basis(), RefundSendKey.NEW, OPENED_AT.plusSeconds(30), POLICY)
				.orElseThrow();

			RefundBasis lateFirst = new RefundBasis(RefundStatus.IN_PROGRESS, 0, 0, OPENED_AT.plusSeconds(1), null);
			assertThat(refund.markUnknown(lateFirst, RefundPendingAnswer.NO_ANSWER)).isFalse();
			assertThat(refund.basis()).isEqualTo(second);
		}

		@DisplayName("답을 기다리는 환불이 아니면 답을 반영하지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = "IN_PROGRESS", mode = EnumSource.Mode.EXCLUDE)
		void markUnknown_whenNotInProgress_doesNothing(RefundStatus status) {
			Refund refund = refundIn(status);
			RefundBasis basis = refund.basis();

			assertThat(refund.markUnknown(basis, RefundPendingAnswer.NO_ANSWER)).isFalse();
			assertThat(refund.reviewByAnswer(basis, RefundReviewCode.CANCEL_NOT_ALLOWED, "X", null)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(status);
		}
	}

	@Nested
	@DisplayName("환불 대사")
	class Reconcile {

		@DisplayName("보낸 지 90초가 지난 보내는 중 환불을 집으면 답을 못 받은 결과 모름이 되고 대사 횟수가 오른다")
		@Test
		void claimForReconcile_whenInProgressPastGrace_marksNoAnswer() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			LocalDateTime now = OPENED_AT.plusSeconds(1).plusSeconds(90).plus(MICRO).withNano(987_654_321);

			RefundBasis basis = refund.claimForReconcile(refund.basis(), now, POLICY).orElseThrow();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
			assertThat(refund.getReconcileCount()).isEqualTo(1);
			assertThat(refund.getLastReconcileAt()).isEqualTo(now.withNano(987_654_000));
			assertThat(basis).isEqualTo(refund.basis());
		}

		@DisplayName("보낸 지 90초가 안 된 보내는 중 환불은 집지 않는다")
		@Test
		void claimForReconcile_whenInProgressWithinGrace_doesNotClaim() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			assertThat(refund.claimForReconcile(refund.basis(), OPENED_AT.plusSeconds(91), POLICY)).isEmpty();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(refund.getReconcileCount()).isZero();
		}

		@DisplayName("결과를 모르는 환불을 집으면 보류한 답은 그대로 두고 대사 횟수만 오른다")
		@Test
		void claimForReconcile_whenUnknown_raisesCountOnly() {
			Refund refund = unknownRefund(RefundPendingAnswer.REJECTED);

			refund.claimForReconcile(refund.basis(), OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
			assertThat(refund.getReconcileCount()).isEqualTo(1);
		}

		@DisplayName("두 대사가 같은 값을 보고 집으면 뒤의 것은 물러난다")
		@Test
		void claimForReconcile_whenAnotherPickedFirst_doesNotClaim() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);
			RefundBasis observed = refund.basis();

			refund.claimForReconcile(observed, OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			assertThat(refund.claimForReconcile(observed, OPENED_AT.plusMinutes(1), POLICY)).isEmpty();
			assertThat(refund.getReconcileCount()).isEqualTo(1);
		}

		@DisplayName("지금 시각으로 열린 지 1시간이 됐으면 1시간 넘기기의 몫이라 집지 않는다")
		@Test
		void claimForReconcile_whenHandOverDue_doesNotClaim() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);

			assertThat(refund.claimForReconcile(refund.basis(), OPENED_AT.plusHours(1), POLICY)).isEmpty();
			assertThat(refund.claimForReconcile(refund.basis(), OPENED_AT.plusHours(1).minus(MICRO), POLICY))
				.isPresent();
		}

		@DisplayName("조회에 표시가 붙은 끝나지 않은 취소가 있으면 결과 모름인 채 보류한 답만 바꾼다")
		@Test
		void holdAnswerMismatch_whenBasisMatches_changesPendingAnswerOnly() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);
			RefundBasis basis = refund.claimForReconcile(refund.basis(), OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			assertThat(refund.holdAnswerMismatch(basis)).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
			assertThat(refund.basis()).isEqualTo(basis);
		}

		@DisplayName("조회 결과로 넘기면 완료되지 않음이고 결제사 코드와 환불 거절 사유는 비우며 마지막 답의 뜻은 그대로다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"CLAIMED_CANCELED", "REJECTED"})
		void reviewByLookup_whenBasisMatches_keepsPendingAnswer(RefundPendingAnswer pendingAnswer) {
			Refund refund = unknownRefund(pendingAnswer);
			RefundBasis basis = refund.claimForReconcile(refund.basis(), OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			assertThat(refund.reviewByLookup(basis, RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED)).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
			assertThat(refund.getReviewDetail()).isNull();
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
			assertThat(refund.getPendingAnswer()).isEqualTo(pendingAnswer);
		}

		@DisplayName("조회에 금액이 다른 표시 취소가 있어 넘기면 완료되지 않음이다")
		@Test
		void reviewByLookup_whenAmountMismatch_isNotCompleted() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);
			RefundBasis basis = refund.claimForReconcile(refund.basis(), OPENED_AT.plusMinutes(1), POLICY).orElseThrow();

			refund.reviewByLookup(basis, RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);

			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		}

		@DisplayName("조회한 뒤 다른 대사가 다시 집었으면 앞 조회의 결과로 바꾸지 않는다")
		@Test
		void reviewByLookup_whenPickedAgainAfterLookup_doesNothing() {
			Refund refund = unknownRefund(RefundPendingAnswer.CLAIMED_CANCELED);
			RefundBasis first = refund.claimForReconcile(refund.basis(), OPENED_AT.plusMinutes(1), POLICY).orElseThrow();
			refund.claimForReconcile(first, OPENED_AT.plusMinutes(2), POLICY).orElseThrow();

			assertThat(refund.reviewByLookup(first, RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED)).isFalse();
			assertThat(refund.holdAnswerMismatch(first)).isFalse();
			assertThat(refund.claimForSend(first, RefundSendKey.SAME, OPENED_AT.plusMinutes(2), POLICY)).isEmpty();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		}
	}

	@Nested
	@DisplayName("1시간 넘기기")
	class HandOver {

		@DisplayName("열린 지 1시간이 되는 순간 결제사를 부르지 않고 사람이 처리로 넘기고, 그 직전이면 넘기지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = {"READY", "IN_PROGRESS", "UNKNOWN"})
		void handOver_whenAroundOneHour_handsOverAtBoundary(RefundStatus status) {
			Refund refund = refundIn(status);
			LocalDateTime boundary = OPENED_AT.plusHours(1);

			assertThat(refund.handOver(refund.basis(), boundary.minus(MICRO), POLICY)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(status);

			assertThat(refund.handOver(refund.basis(), boundary, POLICY)).isTrue();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
			assertThat(refund.getReviewDetail()).isNull();
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
		}

		@DisplayName("1시간 넘기기는 답을 기다리던 환불이면 답을 받지 못한 것으로 남기고, 그 밖에는 마지막 답의 뜻을 그대로 둔다")
		@Test
		void handOver_whenHandedOver_leavesPendingAnswerPerStatus() {
			LocalDateTime boundary = OPENED_AT.plusHours(1);
			Refund ready = openedRefund();
			Refund inProgress = inProgressRefund(OPENED_AT.plusSeconds(1));
			Refund unknown = unknownRefund(RefundPendingAnswer.REJECTED);

			ready.handOver(ready.basis(), boundary, POLICY);
			inProgress.handOver(inProgress.basis(), boundary, POLICY);
			unknown.handOver(unknown.basis(), boundary, POLICY);

			assertThat(ready.getPendingAnswer()).isNull();
			assertThat(inProgress.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
			assertThat(unknown.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		}

		@DisplayName("고를 때 본 값과 지금 행이 다르면 넘기지 않는다")
		@Test
		void handOver_whenObservedIsStale_doesNothing() {
			Refund refund = unknownRefund(RefundPendingAnswer.NO_ANSWER);
			RefundBasis observed = refund.basis();
			refund.claimForReconcile(observed, OPENED_AT.plusMinutes(59), POLICY).orElseThrow();

			assertThat(refund.handOver(observed, OPENED_AT.plusHours(1), POLICY)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		}

		@DisplayName("완료나 사람이 처리인 환불은 넘기지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = {"SUCCEEDED", "MANUAL_REVIEW"})
		void handOver_whenSettledOrReviewed_doesNothing(RefundStatus status) {
			Refund refund = refundIn(status);
			RefundReviewCode before = refund.getReviewCode();

			assertThat(refund.handOver(refund.basis(), OPENED_AT.plusHours(2), POLICY)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(status);
			assertThat(refund.getReviewCode()).isEqualTo(before);
		}
	}

	@Nested
	@DisplayName("완료 알림")
	class CompletionNotice {

		@DisplayName("운영자 환불 대상을 거쳐 한 번 취소로 완료된 환불은 완료 알림을 보내지 않는다")
		@Test
		void needsCompletionNotice_whenReviewedThenConfirmedOnce_isFalse() {
			Refund refund = manualReviewRefund();
			refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), claimedForRetry(refund), RefundStatus.MANUAL_REVIEW);

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.needsCompletionNotice()).isFalse();
		}

		@DisplayName("결제사에서 두 번 취소된 채 완료된 환불은 완료 알림을 보내야 하고, 보낸 뒤에는 아니다")
		@Test
		void needsCompletionNotice_whenDuplicateCancel_isTrueUntilRecorded() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT), cancel("tx-2", OPENED_AT.plusSeconds(1))),
				refund.basis(), RefundStatus.IN_PROGRESS);

			assertThat(refund.needsCompletionNotice()).isTrue();

			assertThat(refund.recordCompletionNotified(OPENED_AT.plusHours(2).withNano(999_999_999))).isTrue();
			assertThat(refund.getCompletionNotifyAt()).isEqualTo(OPENED_AT.plusHours(2).withNano(999_999_000));
			assertThat(refund.needsCompletionNotice()).isFalse();
		}

		@DisplayName("운영자 환불 대상을 거쳐 두 번 취소된 채 완료된 환불은 완료 알림을 보내야 한다")
		@Test
		void needsCompletionNotice_whenReviewedThenDuplicateCancel_isTrue() {
			Refund refund = manualReviewRefund();
			refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT), cancel("tx-2", OPENED_AT.plusSeconds(1))),
				claimedForRetry(refund), RefundStatus.MANUAL_REVIEW);

			assertThat(refund.needsCompletionNotice()).isTrue();
		}

		@DisplayName("한 번 취소로 바로 완료된 환불은 완료 알림을 보내지 않는다")
		@Test
		void needsCompletionNotice_whenPlainConfirm_isFalse() {
			assertThat(succeededRefund().needsCompletionNotice()).isFalse();
		}

		@DisplayName("완료 알림 시각은 완료된 환불에만 남는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
		void recordCompletionNotified_whenNotSucceeded_doesNothing(RefundStatus status) {
			Refund refund = refundIn(status);

			assertThat(refund.recordCompletionNotified(OPENED_AT.plusHours(2))).isFalse();
			assertThat(refund.getCompletionNotifyAt()).isNull();
			assertThat(refund.needsCompletionNotice()).isFalse();
		}
	}

	@Nested
	@DisplayName("운영자 환불 대상인 이유와 환불 거절 사유")
	class ReviewReason {

		@DisplayName("운영자 환불 대상이 아닌 환불은 이유와 환불 거절 사유가 없다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = "MANUAL_REVIEW", mode = EnumSource.Mode.EXCLUDE)
		void reviewReason_whenNotManualReview_isNull(RefundStatus status) {
			Refund refund = refundIn(status);

			assertThat(refund.reviewReason()).isNull();
			assertThat(refund.rejectReason()).isNull();
		}

		@DisplayName("결제사 거절로 넘어간 환불이 결제사 취소로 완료되면 이유와 환불 거절 사유가 없고 까닭은 남는다")
		@Test
		void reviewReason_whenConfirmedFromManualReview_isNull() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			refund.reviewByAnswer(refund.basis(), RefundReviewCode.PG_REFUND_REJECTED, "REFUND_REJECTED",
				"환불이 거절됐습니다.");

			refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), claimedForRetry(refund), RefundStatus.MANUAL_REVIEW);

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.reviewReason()).isNull();
			assertThat(refund.rejectReason()).isNull();
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_REFUND_REJECTED);
		}
	}

	@Nested
	@DisplayName("서버가 보낸 취소 가르기")
	class SentByServer {

		@DisplayName("사유가 [RF-로 시작하면 어느 환불·시도의 취소든 서버가 보낸 취소다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {
			"[" + REFUND_KEY + "-0] ORDER_CANCELED",
			"[" + REFUND_KEY + "-3] PAYMENT_ABANDONED",
			"[RF-ffffffffffffffffffffffffffffffff-0]"
		})
		void isSentByServer_whenReasonStartsWithServerMark_isTrue(String cancelReason) {
			assertThat(Refund.isSentByServer(cancelReason)).isTrue();
		}

		@DisplayName("사유가 없거나 [RF-로 시작하지 않으면 서버가 보내지 않은 취소다")
		@ParameterizedTest(name = "\"{0}\"")
		@NullSource
		@ValueSource(strings = {
			"",
			"구매자 요청으로 직접 취소",
			REFUND_KEY + "-0 ORDER_CANCELED",
			" [" + REFUND_KEY + "-0] ORDER_CANCELED",
			"[rf-0123456789abcdef0123456789abcdef-0] ORDER_CANCELED",
			"상점관리자 취소 [" + REFUND_KEY + "-0]"
		})
		void isSentByServer_whenReasonMissingOrWithoutServerMark_isFalse(String cancelReason) {
			assertThat(Refund.isSentByServer(cancelReason)).isFalse();
		}
	}

	@Nested
	@DisplayName("결제사 취소로 완료")
	class ConfirmPgCancel {

		@DisplayName("두 번 취소됐으면 먼저 성립한 취소의 거래 키를 남기고 이중 취소 표시와 모든 거래 키를 남긴다")
		@Test
		void confirmPgCancel_whenTwoCancels_keepsEarliestAndAllKeys() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			boolean confirmed = refund.confirmPgCancel(
				List.of(cancel("tx-late", OPENED_AT.plusMinutes(1)), cancel("tx-early", OPENED_AT)),
				refund.basis(), RefundStatus.IN_PROGRESS);

			assertThat(confirmed).isTrue();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.getPgTransactionId()).isEqualTo("tx-early");
			assertThat(refund.isPgDuplicateCancel()).isTrue();
			assertThat(refund.getPgDuplicateDetail()).contains("tx-late", "tx-early");
		}

		@DisplayName("취소 시각을 못 읽은 항목은 뒤로 미룬다")
		@Test
		void confirmPgCancel_whenCanceledAtMissing_prefersKnownTime() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));

			refund.confirmPgCancel(List.of(cancel("tx-unknown", null), cancel("tx-known", OPENED_AT)),
				refund.basis(), RefundStatus.IN_PROGRESS);

			assertThat(refund.getPgTransactionId()).isEqualTo("tx-known");
		}

		@DisplayName("사람이 처리를 거친 환불이 완료돼도 그 까닭은 남는다")
		@Test
		void confirmPgCancel_whenFromManualReview_keepsReviewCode() {
			Refund refund = manualReviewRefund();

			assertThat(refund.confirmPgCancel(
				List.of(cancel("tx-1", OPENED_AT)), claimedForRetry(refund), RefundStatus.MANUAL_REVIEW)).isTrue();
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_REFUND_REJECTED);
			assertThat(refund.isPgDuplicateCancel()).isFalse();
		}

		@DisplayName("완료된 환불에서 나가는 전이는 없다")
		@Test
		void transitions_whenSucceeded_changeNothing() {
			Refund refund = succeededRefund();
			RefundBasis basis = refund.basis();

			assertThat(refund.confirmPgCancel(List.of(cancel("tx-2", OPENED_AT)), basis, RefundStatus.SUCCEEDED))
				.isFalse();
			assertThat(refund.claimForSend(basis, RefundSendKey.SAME, OPENED_AT.plusSeconds(5), POLICY)).isEmpty();
			assertThat(refund.claimForReconcile(basis, OPENED_AT.plusMinutes(5), POLICY)).isEmpty();
			assertThat(refund.handOver(basis, OPENED_AT.plusHours(2), POLICY)).isFalse();
			assertThat(refund.markUnknown(basis, RefundPendingAnswer.NO_ANSWER)).isFalse();
			assertThat(refund.holdAnswerMismatch(basis)).isFalse();
			assertThat(refund.reviewByAnswer(basis, RefundReviewCode.PG_REFUND_REJECTED, "X", null)).isFalse();
			assertThat(refund.reviewByLookup(basis, RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.getPgTransactionId()).isEqualTo("tx-1");
		}

		@DisplayName("접수 상태는 결제사 취소로 완료하지 않는다 — 보낸 적이 없다")
		@Test
		void confirmPgCancel_whenReady_doesNothing() {
			Refund refund = openedRefund();

			assertThat(refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), refund.basis(), RefundStatus.READY))
				.isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		}
	}

	@Nested
	@DisplayName("운영자 환불")
	class Retry {

		private static final LocalDateTime RETRY_AT = OPENED_AT.plusHours(2);
		private static final Duration RETRY_STALE = Duration.ofMinutes(1);
		private static final Duration SEND_GRACE = Duration.ofSeconds(90);

		/** 마지막으로 보낸 지 오래된 운영자 환불 대상. 마지막 답의 뜻만 원하는 값으로 둔다 */
		private Refund reviewedWithAnswer(RefundPendingAnswer pendingAnswer) {
			Refund refund = manualReviewRefund();
			ReflectionTestUtils.setField(refund, "pendingAnswer", pendingAnswer);
			return refund;
		}

		/** 보낸 적 없이 1시간에 넘어간 운영자 환불 대상 */
		private Refund reviewedWithoutSend() {
			Refund refund = openedRefund();
			refund.handOver(refund.basis(), OPENED_AT.plusHours(1), POLICY);
			return refund;
		}

		@DisplayName("운영자 환불 대상을 집으면 시작 시각을 마이크로초로 잘라 남기고 상태는 그대로이며 그 근거를 돌려준다")
		@Test
		void claimRetry_whenManualReview_stampsStartAndKeepsStatus() {
			Refund refund = manualReviewRefund();

			RetryClaim claim = refund.claimRetry(RETRY_AT.withNano(999_999_999), POLICY);

			assertThat(claim.outcome()).isEqualTo(RetryClaim.Outcome.CLAIMED);
			assertThat(refund.getRetryStartedAt()).isEqualTo(RETRY_AT.withNano(999_999_000));
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(claim.basis()).isEqualTo(refund.basis());
		}

		@DisplayName("다른 운영자 환불이 집은 지 1분이 되기까지는 집지 않고, 1분이 지나면 멈춘 것으로 보고 새로 집는다")
		@Test
		void claimRetry_whenClaimedWithinOneMinute_isBusyUntilStale() {
			Refund refund = manualReviewRefund();
			refund.claimRetry(RETRY_AT, POLICY);
			RefundBasis claimed = refund.basis();

			assertThat(refund.claimRetry(RETRY_AT.plus(RETRY_STALE), POLICY).outcome())
				.isEqualTo(RetryClaim.Outcome.BUSY);
			assertThat(refund.basis()).isEqualTo(claimed);

			RetryClaim again = refund.claimRetry(RETRY_AT.plus(RETRY_STALE).plus(MICRO), POLICY);

			assertThat(again.outcome()).isEqualTo(RetryClaim.Outcome.CLAIMED);
			assertThat(refund.getRetryStartedAt()).isEqualTo(RETRY_AT.plus(RETRY_STALE).plus(MICRO));
		}

		@DisplayName("완료된 환불은 집지 않고 이미 완료라고 돌려준다")
		@Test
		void claimRetry_whenSucceeded_isAlreadySucceeded() {
			Refund refund = succeededRefund();
			RefundBasis before = refund.basis();

			assertThat(refund.claimRetry(RETRY_AT, POLICY).outcome()).isEqualTo(RetryClaim.Outcome.ALREADY_SUCCEEDED);
			assertThat(refund.basis()).isEqualTo(before);
		}

		@DisplayName("아직 서버가 진행하는 환불은 집지 않고 운영자 환불할 수 없다고 돌려준다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = {"READY", "IN_PROGRESS", "UNKNOWN"})
		void claimRetry_whenStillInServerFlow_isNotRetryable(RefundStatus status) {
			Refund refund = refundIn(status);
			RefundBasis before = refund.basis();

			assertThat(refund.claimRetry(RETRY_AT, POLICY).outcome()).isEqualTo(RetryClaim.Outcome.NOT_RETRYABLE);
			assertThat(refund.basis()).isEqualTo(before);
		}

		@DisplayName("보낸 적이 없으면 처음 키로 보내고, 보낸 시각과 시작 시각을 새로 찍고 마지막 답의 뜻을 답 없음으로 둔다")
		@Test
		void prepareRetrySend_whenNeverSent_usesSameKey() {
			Refund refund = reviewedWithoutSend();
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();
			LocalDateTime sendAt = RETRY_AT.plusSeconds(3);

			RetrySendPreparation preparation = refund.prepareRetrySend(claimed, sendAt, POLICY);

			assertThat(preparation.outcome()).isEqualTo(RetrySendPreparation.Outcome.PREPARED);
			assertThat(preparation.pgIdempotencyKey()).isEqualTo(REFUND_KEY + "-0");
			assertThat(preparation.basis()).isEqualTo(refund.basis());
			assertThat(refund.getAttemptSeq()).isZero();
			assertThat(refund.getLastRequestedAt()).isEqualTo(sendAt);
			assertThat(refund.getRetryStartedAt()).isEqualTo(sendAt);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		}

		@DisplayName("마지막으로 보낸 취소의 답이 처리했을 수 있는 뜻이면 같은 키로 보낸다")
		@ParameterizedTest(name = "{0}")
		@NullSource
		@EnumSource(value = RefundPendingAnswer.class, names = {"NO_ANSWER", "IN_FLIGHT", "ANSWER_MISMATCH"})
		void prepareRetrySend_whenMaybeProcessed_usesSameKey(RefundPendingAnswer pendingAnswer) {
			Refund refund = reviewedWithAnswer(pendingAnswer);
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();

			RetrySendPreparation preparation = refund.prepareRetrySend(claimed, RETRY_AT, POLICY);

			assertThat(preparation.outcome()).isEqualTo(RetrySendPreparation.Outcome.PREPARED);
			assertThat(preparation.pgIdempotencyKey()).isEqualTo(REFUND_KEY + "-0");
			assertThat(refund.getAttemptSeq()).isZero();
		}

		@DisplayName("결제사가 처리하지 않았다고 답했고 보낸 지 90초가 지났으면 시도 번호를 올린 새 키로 보낸다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"REJECTED", "CLAIMED_CANCELED"})
		void prepareRetrySend_whenSaidNotProcessedAndGracePassed_usesNewKey(RefundPendingAnswer pendingAnswer) {
			Refund refund = reviewedWithAnswer(pendingAnswer);
			LocalDateTime sendAt = refund.getLastRequestedAt().plus(SEND_GRACE).plus(MICRO);
			RefundBasis claimed = refund.claimRetry(sendAt, POLICY).basis();

			RetrySendPreparation preparation = refund.prepareRetrySend(claimed, sendAt, POLICY);

			assertThat(preparation.outcome()).isEqualTo(RetrySendPreparation.Outcome.PREPARED);
			assertThat(preparation.pgIdempotencyKey()).isEqualTo(REFUND_KEY + "-1");
			assertThat(refund.getAttemptSeq()).isEqualTo(1);
			assertThat(refund.getPgIdempotencyKey()).isEqualTo(REFUND_KEY + "-1");
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		}

		@DisplayName("결제사가 처리하지 않았다고 답했어도 보낸 지 90초가 되기까지는 보내지 않고 아무것도 바꾸지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"REJECTED", "CLAIMED_CANCELED"})
		void prepareRetrySend_whenSaidNotProcessedWithinGrace_isTooSoon(RefundPendingAnswer pendingAnswer) {
			Refund refund = reviewedWithAnswer(pendingAnswer);
			LocalDateTime sendAt = refund.getLastRequestedAt().plus(SEND_GRACE);
			RefundBasis claimed = refund.claimRetry(sendAt, POLICY).basis();

			RetrySendPreparation preparation = refund.prepareRetrySend(claimed, sendAt, POLICY);

			assertThat(preparation.outcome()).isEqualTo(RetrySendPreparation.Outcome.RESEND_TOO_SOON);
			assertThat(refund.basis()).isEqualTo(claimed);
			assertThat(refund.getPendingAnswer()).isEqualTo(pendingAnswer);
			assertThat(refund.getPgIdempotencyKey()).isEqualTo(REFUND_KEY + "-0");
		}

		@DisplayName("집은 뒤 1분이 지나 다른 운영자 환불이 집었으면 보내기 직전 확인에서 물러나고 아무것도 바꾸지 않는다")
		@Test
		void prepareRetrySend_whenClaimedByAnother_isStale() {
			Refund refund = manualReviewRefund();
			RefundBasis mine = refund.claimRetry(RETRY_AT, POLICY).basis();
			LocalDateTime otherAt = RETRY_AT.plus(RETRY_STALE).plusSeconds(1);
			refund.claimRetry(otherAt, POLICY);
			RefundBasis others = refund.basis();

			RetrySendPreparation preparation = refund.prepareRetrySend(mine, otherAt.plusSeconds(1), POLICY);

			assertThat(preparation.outcome()).isEqualTo(RetrySendPreparation.Outcome.STALE);
			assertThat(refund.basis()).isEqualTo(others);
		}

		@DisplayName("보내지 않고 끝나면 까닭과 이유가 그 시도의 결과로 바뀌고 환불 거절 사유는 비워지며, 마지막 답의 뜻과 보낸 시각은 그대로이고 시작 시각이 비워진다")
		@Test
		void settleRetryWithoutSend_whenRejectedBefore_replacesReasonAndKeepsAnswer() {
			Refund refund = inProgressRefund(OPENED_AT.plusSeconds(1));
			refund.reviewByAnswer(refund.basis(), RefundReviewCode.PG_REFUND_REJECTED, "REFUND_REJECTED",
				"환불이 거절됐습니다.");
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();

			assertThat(refund.settleRetryWithoutSend(claimed, RefundReviewCode.PG_LOOKUP_UNANSWERED)).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_LOOKUP_UNANSWERED);
			assertThat(refund.reviewReason()).isEqualTo(RefundReviewReason.NOT_COMPLETED);
			assertThat(refund.rejectReason()).isNull();
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
			assertThat(refund.getLastRequestedAt()).isEqualTo(OPENED_AT.plusSeconds(1));
			assertThat(refund.getRetryStartedAt()).isNull();
		}

		@DisplayName("운영자 환불이 받은 답마다 까닭·환불 거절 사유·마지막 답의 뜻이 정해지고 시작 시각이 비워진다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(RetryAnswerCase.class)
		void settleRetryAnswer_whenAnswered_followsAnswerTable(RetryAnswerCase answerCase) {
			Refund refund = reviewedWithoutSend();
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();
			RefundBasis sent = refund.prepareRetrySend(claimed, RETRY_AT, POLICY).basis();

			assertThat(refund.settleRetryAnswer(sent, answerCase.answer, "PG_CODE", "결제사 문구")).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(answerCase.reviewCode);
			assertThat(refund.getReviewDetail()).isEqualTo("PG_CODE");
			assertThat(refund.rejectReason()).isEqualTo(answerCase.rejectReason);
			assertThat(refund.getPendingAnswer()).isEqualTo(answerCase.pendingAnswer);
			assertThat(refund.getRetryStartedAt()).isNull();
		}

		@DisplayName("보내기 직전 확인 뒤 근거가 바뀌었으면 답을 반영하지 않는다")
		@Test
		void settleRetryAnswer_whenBasisStale_doesNothing() {
			Refund refund = manualReviewRefund();
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();
			RefundBasis sent = refund.prepareRetrySend(claimed, RETRY_AT, POLICY).basis();
			refund.claimRetry(RETRY_AT.plus(RETRY_STALE).plusSeconds(1), POLICY);
			RefundBasis others = refund.basis();

			assertThat(refund.settleRetryAnswer(sent, PgCancelAnswer.notCancelable(
				RefundReviewCode.CANCEL_DEADLINE_EXPIRED), "EXCEED_MAX_REFUND_DUE", "기한 초과")).isFalse();
			assertThat(refund.basis()).isEqualTo(others);
			assertThat(refund.settleRetryWithoutSend(sent, RefundReviewCode.PG_LOOKUP_UNANSWERED)).isFalse();
			assertThat(refund.releaseRetry(sent)).isFalse();
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.PG_REFUND_REJECTED);
		}

		@DisplayName("성립한 답은 완료 전이로 반영하므로 넘기면 부르는 쪽의 결함이다")
		@Test
		void settleRetryAnswer_whenSucceeded_throws() {
			Refund refund = manualReviewRefund();
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();

			assertThatThrownBy(() -> refund.settleRetryAnswer(
				claimed, PgCancelAnswer.succeeded(List.of(cancel("tx-1", OPENED_AT))), null, null))
				.isInstanceOf(IllegalArgumentException.class);
		}

		@DisplayName("집기를 놓으면 시작 시각만 비워진다")
		@Test
		void releaseRetry_whenClaimed_clearsOnlyStart() {
			Refund refund = reviewedWithoutSend();
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();
			RefundBasis sent = refund.prepareRetrySend(claimed, RETRY_AT, POLICY).basis();

			assertThat(refund.releaseRetry(sent)).isTrue();

			assertThat(refund.getRetryStartedAt()).isNull();
			assertThat(refund.getLastRequestedAt()).isEqualTo(RETRY_AT);
			assertThat(refund.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		}

		@DisplayName("운영자 환불이 집지 않은 운영자 환불 대상은 결제사 취소로 완료하지 않는다")
		@Test
		void confirmPgCancel_whenManualReviewNotClaimed_doesNothing() {
			Refund refund = manualReviewRefund();

			assertThat(refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), refund.basis(),
				RefundStatus.MANUAL_REVIEW)).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		}

		@DisplayName("운영자 환불이 집은 동안 결제사 취소로 완료하면 시작 시각과 마지막 답의 뜻이 비워진다")
		@Test
		void confirmPgCancel_whenClaimedForRetry_clearsStartAndAnswer() {
			Refund refund = reviewedWithAnswer(RefundPendingAnswer.REJECTED);
			RefundBasis claimed = refund.claimRetry(RETRY_AT, POLICY).basis();

			assertThat(refund.confirmPgCancel(List.of(cancel("tx-1", OPENED_AT)), claimed,
				RefundStatus.MANUAL_REVIEW)).isTrue();

			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.getRetryStartedAt()).isNull();
			assertThat(refund.getPendingAnswer()).isNull();
		}
	}

	/** 운영자 환불이 받은 답과 그 답으로 남는 값 */
	enum RetryAnswerCase {
		NOT_CANCELABLE(PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			RefundReviewCode.CANCEL_DEADLINE_EXPIRED, "결제사 문구", RefundPendingAnswer.REJECTED),
		AMOUNT_MISMATCH(PgCancelAnswer.amountMismatch(),
			RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH, null, RefundPendingAnswer.ANSWER_MISMATCH),
		UNDETERMINED_NO_ANSWER(PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER),
			RefundReviewCode.PG_CANCEL_UNDETERMINED, null, RefundPendingAnswer.NO_ANSWER),
		UNDETERMINED_IN_FLIGHT(PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT),
			RefundReviewCode.PG_CANCEL_UNDETERMINED, null, RefundPendingAnswer.IN_FLIGHT),
		UNDETERMINED_REJECTED(PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED),
			RefundReviewCode.PG_CANCEL_UNDETERMINED, null, RefundPendingAnswer.REJECTED),
		UNDETERMINED_CLAIMED_CANCELED(PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED),
			RefundReviewCode.PG_CANCEL_UNDETERMINED, null, RefundPendingAnswer.CLAIMED_CANCELED);

		private final PgCancelAnswer answer;
		private final RefundReviewCode reviewCode;
		private final String rejectReason;
		private final RefundPendingAnswer pendingAnswer;

		RetryAnswerCase(PgCancelAnswer answer, RefundReviewCode reviewCode, String rejectReason,
			RefundPendingAnswer pendingAnswer) {
			this.answer = answer;
			this.reviewCode = reviewCode;
			this.rejectReason = rejectReason;
			this.pendingAnswer = pendingAnswer;
		}
	}
}
