package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.policy.RefundRecheckDecision.Action;

class RefundRecheckPolicyTest {

	private static final String REFUND_KEY = "RF-0123456789abcdef0123456789abcdef";
	private static final long AMOUNT = 10_000;
	private static final List<PgRefundCancel> CANCELS = List.of(
		new PgRefundCancel(REFUND_KEY, true, AMOUNT, "tx-1", OffsetDateTime.parse("2026-01-01T12:00:00+09:00")));

	@Nested
	@DisplayName("보낸 취소의 답")
	class OnAnswer {

		private RefundRecheckDecision decide(PgCancelAnswer answer) {
			return RefundRecheckPolicy.decideOnAnswer(RefundStatus.IN_PROGRESS, answer);
		}

		@DisplayName("답에 이 환불의 결제사 취소가 있으면 그 취소로 완료한다")
		@Test
		void decideOnAnswer_whenSucceeded_succeedsWithCancels() {
			RefundRecheckDecision decision = decide(PgCancelAnswer.succeeded(CANCELS));

			assertThat(decision.action()).isEqualTo(Action.SUCCEED);
			assertThat(decision.cancels()).isEqualTo(CANCELS);
			assertThat(decision.errorLog()).isFalse();
		}

		@DisplayName("표시가 붙은 끝난 취소의 금액이 다르면 바로 사람이 처리로 넘기고 에러 로그 대상이다")
		@Test
		void decideOnAnswer_whenAmountMismatch_reviewsWithErrorLog() {
			RefundRecheckDecision decision = decide(PgCancelAnswer.amountMismatch());

			assertThat(decision.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
			assertThat(decision.errorLog()).isTrue();
		}

		@DisplayName("처리했다는 답에 표시가 붙은 취소가 없거나 끝나지 않았으면 보류하고 에러 로그 대상이다")
		@Test
		void decideOnAnswer_whenAnswerMismatch_holdsWithErrorLog() {
			RefundRecheckDecision decision = decide(PgCancelAnswer.undetermined(RefundPendingAnswer.ANSWER_MISMATCH));

			assertThat(decision.action()).isEqualTo(Action.HOLD);
			assertThat(decision.pendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
			assertThat(decision.errorLog()).isTrue();
		}

		@DisplayName("그 밖의 판단할 수 없는 답은 그 뜻을 보류한 답으로 남기고 에러 로그 대상이 아니다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"NO_ANSWER", "IN_FLIGHT", "CLAIMED_CANCELED",
			"REJECTED"})
		void decideOnAnswer_whenUndetermined_holdsThatAnswer(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(PgCancelAnswer.undetermined(pendingAnswer));

			assertThat(decision.action()).isEqualTo(Action.HOLD);
			assertThat(decision.pendingAnswer()).isEqualTo(pendingAnswer);
			assertThat(decision.errorLog()).isFalse();
			assertThat(decision.sendKey()).isEmpty();
		}

		@DisplayName("취소 기한 지남·부분취소 불가·결제사 환불 거절은 바로 사람이 처리로 넘기고 그 까닭을 남긴다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundReviewCode.class, names = {"CANCEL_DEADLINE_EXPIRED", "CANCEL_NOT_ALLOWED",
			"PG_REFUND_REJECTED"})
		void decideOnAnswer_whenNotCancelable_reviewsWithThatCode(RefundReviewCode reviewCode) {
			RefundRecheckDecision decision = decide(PgCancelAnswer.notCancelable(reviewCode));

			assertThat(decision.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isEqualTo(reviewCode);
			assertThat(decision.errorLog()).isFalse();
		}

		@DisplayName("답을 기다리는 환불이 아니면 그사이 다른 흐름이 정한 것이라 그대로 둔다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundStatus.class, names = "IN_PROGRESS", mode = EnumSource.Mode.EXCLUDE)
		void decideOnAnswer_whenNotInProgress_leaves(RefundStatus status) {
			RefundRecheckDecision decision = RefundRecheckPolicy.decideOnAnswer(status, PgCancelAnswer.succeeded(CANCELS));

			assertThat(decision.action()).isEqualTo(Action.LEAVE);
		}
	}

	@Nested
	@DisplayName("결과를 모르는 환불의 조회")
	class OnLookupForUnknown {

		private RefundRecheckDecision decide(RefundPendingAnswer pendingAnswer, PgRefundLookup lookup) {
			return RefundRecheckPolicy.decideOnLookup(RefundStatus.UNKNOWN, pendingAnswer, AMOUNT, lookup, false);
		}

		private RefundRecheckDecision decideStopped(RefundPendingAnswer pendingAnswer, PgRefundLookup lookup) {
			return RefundRecheckPolicy.decideOnLookup(RefundStatus.UNKNOWN, pendingAnswer, AMOUNT, lookup, true);
		}

		@DisplayName("조회에 이 환불의 결제사 취소가 있으면 보류한 답과 상관없이 완료한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(RefundPendingAnswer.class)
		void decideOnLookup_whenFound_succeeds(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.found(CANCELS, 0L));

			assertThat(decision.action()).isEqualTo(Action.SUCCEED);
			assertThat(decision.cancels()).isEqualTo(CANCELS);
		}

		@DisplayName("표시가 붙은 끝난 취소의 금액이 다르면 보내지 않고 바로 사람이 처리로 넘기며 에러 로그 대상이다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(RefundPendingAnswer.class)
		void decideOnLookup_whenAmountMismatch_reviewsWithErrorLog(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.amountMismatch(20_000L));

			assertThat(decision.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
			assertThat(decision.errorLog()).isTrue();
		}

		@DisplayName("표시가 붙은 취소가 끝나지 않았으면 보내지 않고 보류한 답을 바꾸며 에러 로그 대상이다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(RefundPendingAnswer.class)
		void decideOnLookup_whenNotDone_holdsAnswerMismatchWithErrorLog(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.notDone(20_000L));

			assertThat(decision.action()).isEqualTo(Action.HOLD);
			assertThat(decision.pendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
			assertThat(decision.errorLog()).isTrue();
		}

		@DisplayName("조회가 답을 못 받았거나 결제를 못 찾았으면 보내지 않고 그대로 둔다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(RefundPendingAnswer.class)
		void decideOnLookup_whenUnanswered_leaves(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.unanswered());

			assertThat(decision.action()).isEqualTo(Action.LEAVE);
			assertThat(decision.sendKey()).isEmpty();
		}

		@DisplayName("처리하지 않았다는 답 뒤 이 환불의 취소가 없고 잔액이 모자라면 사람이 처리로 넘긴다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"REJECTED", "CLAIMED_CANCELED"})
		void decideOnLookup_whenNoneAndBalanceShort_reviewsAsAmountExceeded(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.none(AMOUNT - 1));

			assertThat(decision.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
			assertThat(decision.errorLog()).isFalse();
		}

		@DisplayName("이미 취소됐다거나 남은 금액이 모자란다는 답 뒤 이 환불의 취소가 없으면 잔액이 있어도 사람이 처리로 넘긴다")
		@Test
		void decideOnLookup_whenNoneAfterClaimedCanceled_reviewsAsAmountExceeded() {
			RefundRecheckDecision decision = decide(RefundPendingAnswer.CLAIMED_CANCELED, PgRefundLookup.none(AMOUNT));

			assertThat(decision.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
		}

		@DisplayName("처리했다고 답한 뒤 이 환불의 취소가 없으면 보내지 않고 그대로 둔다")
		@Test
		void decideOnLookup_whenNoneAfterAnswerMismatch_leaves() {
			RefundRecheckDecision decision = decide(RefundPendingAnswer.ANSWER_MISMATCH, PgRefundLookup.none(AMOUNT));

			assertThat(decision.action()).isEqualTo(Action.LEAVE);
		}

		@DisplayName("답을 받지 못했거나 앞 요청이 처리 중이었으면 이 환불의 취소가 없을 때 같은 키로 다시 보낸다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"NO_ANSWER", "IN_FLIGHT"})
		void decideOnLookup_whenNoneAfterNoAnswer_resendsWithSameKey(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.none(AMOUNT));

			assertThat(decision.action()).isEqualTo(Action.RESEND_SAME_KEY);
			assertThat(decision.sendKey()).contains(RefundSendKey.SAME);
		}

		@DisplayName("처리하지 않았다는 오류 코드 답 뒤 이 환불의 취소가 없고 잔액이 있으면 새 키로 보낸다")
		@Test
		void decideOnLookup_whenNoneAfterRejected_resendsWithNewKey() {
			RefundRecheckDecision decision = decide(RefundPendingAnswer.REJECTED, PgRefundLookup.none(AMOUNT));

			assertThat(decision.action()).isEqualTo(Action.RESEND_NEW_KEY);
			assertThat(decision.sendKey()).contains(RefundSendKey.NEW);
		}

		@DisplayName("처리하지 않았다는 답 뒤 int 상한을 넘는 환불 금액은 잔액이 그 금액이면 새 키로 보내고 1원 모자라면 사람이 처리로 넘긴다")
		@Test
		void decideOnLookup_whenRefundAmountExceedsInt_comparesFullAmountWithBalance() {
			long refundAmount = 2_970_000_000L;

			RefundRecheckDecision enough = RefundRecheckPolicy.decideOnLookup(RefundStatus.UNKNOWN,
				RefundPendingAnswer.REJECTED, refundAmount, PgRefundLookup.none(2_970_000_000L), false);
			RefundRecheckDecision short1 = RefundRecheckPolicy.decideOnLookup(RefundStatus.UNKNOWN,
				RefundPendingAnswer.REJECTED, refundAmount, PgRefundLookup.none(2_969_999_999L), false);

			assertThat(enough.action()).isEqualTo(Action.RESEND_NEW_KEY);
			assertThat(short1.action()).isEqualTo(Action.MANUAL_REVIEW);
			assertThat(short1.reviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
		}

		@DisplayName("처리했다고 답했거나 답을 받지 못한 환불은 취소가 안 보이고 잔액이 모자라도 금액 초과로 넘기지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"NO_ANSWER", "IN_FLIGHT", "ANSWER_MISMATCH"})
		void decideOnLookup_whenBalanceShortButMaybeProcessed_doesNotReviewAsAmountExceeded(
			RefundPendingAnswer pendingAnswer
		) {
			RefundRecheckDecision decision = decide(pendingAnswer, PgRefundLookup.none(0));

			assertThat(decision.action()).isNotEqualTo(Action.MANUAL_REVIEW);
			assertThat(decision.reviewCode()).isNull();
		}

		@DisplayName("열린 지 55분이 지났으면 다시 보내는 두 줄은 그대로 둠이 된다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RefundPendingAnswer.class, names = {"NO_ANSWER", "IN_FLIGHT", "REJECTED"})
		void decideOnLookup_whenSendStopped_leavesInsteadOfResending(RefundPendingAnswer pendingAnswer) {
			RefundRecheckDecision decision = decideStopped(pendingAnswer, PgRefundLookup.none(AMOUNT));

			assertThat(decision.action()).isEqualTo(Action.LEAVE);
			assertThat(decision.sendKey()).isEmpty();
		}

		@DisplayName("보내기를 멈춰도 다시 보내지 않는 줄은 그대로 판정한다")
		@Test
		void decideOnLookup_whenSendStopped_keepsNonSendingRows() {
			assertThat(decideStopped(RefundPendingAnswer.REJECTED, PgRefundLookup.found(CANCELS, 0L)).action())
				.isEqualTo(Action.SUCCEED);
			assertThat(decideStopped(RefundPendingAnswer.CLAIMED_CANCELED, PgRefundLookup.none(AMOUNT)).action())
				.isEqualTo(Action.MANUAL_REVIEW);
			assertThat(decideStopped(RefundPendingAnswer.NO_ANSWER, PgRefundLookup.notDone((long) AMOUNT)).action())
				.isEqualTo(Action.HOLD);
		}
	}

	@DisplayName("조회 판정은 결과를 모르는 환불 밖의 상태를 그대로 둔다. 운영자 환불 대상으로 넘긴 환불도 완료하지도 다시 보내지도 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundStatus.class, names = "UNKNOWN", mode = EnumSource.Mode.EXCLUDE)
	void decideOnLookup_whenOtherStatus_leaves(RefundStatus status) {
		assertThat(RefundRecheckPolicy.decideOnLookup(
			status, RefundPendingAnswer.NO_ANSWER, AMOUNT, PgRefundLookup.found(CANCELS, 0L), false).action())
			.isEqualTo(Action.LEAVE);
		assertThat(RefundRecheckPolicy.decideOnLookup(
			status, RefundPendingAnswer.REJECTED, AMOUNT, PgRefundLookup.none(AMOUNT), false).action())
			.isEqualTo(Action.LEAVE);
	}

	@Nested
	@DisplayName("운영자 환불")
	class OnRetry {

		@DisplayName("조회에 이 환불의 결제사 취소가 있으면 서버가 보내지 않은 취소가 있어도 그 취소로 완료한다")
		@Test
		void decideOnRetryLookup_whenFound_succeeds() {
			RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryLookup(
				PgRefundLookup.found(CANCELS, 0L).withForeignCancelExists(true));

			assertThat(decision.action()).isEqualTo(RefundRetryDecision.Action.SUCCEED);
			assertThat(decision.cancels()).isEqualTo(CANCELS);
		}

		@DisplayName("조회가 답을 받지 못하면 보내지 않고 조회 실패로 끝낸다")
		@Test
		void decideOnRetryLookup_whenUnanswered_settlesAsLookupUnanswered() {
			RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryLookup(PgRefundLookup.unanswered());

			assertThat(decision.action()).isEqualTo(RefundRetryDecision.Action.SETTLE);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.PG_LOOKUP_UNANSWERED);
			assertThat(decision.errorLog()).isFalse();
		}

		@DisplayName("이 환불 표시가 붙은 취소의 금액이 다르거나 끝나지 않았으면 보내지 않고 에러 로그 대상이다")
		@Test
		void decideOnRetryLookup_whenMarkedCancelMismatches_settlesWithErrorLog() {
			RefundRetryDecision mismatch = RefundRecheckPolicy.decideOnRetryLookup(PgRefundLookup.amountMismatch(0L));
			RefundRetryDecision notDone = RefundRecheckPolicy.decideOnRetryLookup(PgRefundLookup.notDone(0L));

			assertThat(mismatch.action()).isEqualTo(RefundRetryDecision.Action.SETTLE);
			assertThat(mismatch.reviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
			assertThat(mismatch.errorLog()).isTrue();
			assertThat(notDone.action()).isEqualTo(RefundRetryDecision.Action.SETTLE);
			assertThat(notDone.reviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_NOT_DONE);
			assertThat(notDone.errorLog()).isTrue();
		}

		@DisplayName("이 환불의 취소가 없어도 그 결제에 서버가 보내지 않은 취소가 있으면 보내지 않는다")
		@Test
		void decideOnRetryLookup_whenNoneWithForeignCancel_settlesWithoutSend() {
			RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryLookup(
				PgRefundLookup.none(AMOUNT).withForeignCancelExists(true));

			assertThat(decision.action()).isEqualTo(RefundRetryDecision.Action.SETTLE);
			assertThat(decision.reviewCode()).isEqualTo(RefundReviewCode.FOREIGN_CANCEL_EXISTS);
		}

		@DisplayName("이 환불의 취소가 없고 서버가 보내지 않은 취소도 없으면 보낸다")
		@Test
		void decideOnRetryLookup_whenNoneWithoutForeignCancel_sends() {
			RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryLookup(
				PgRefundLookup.none(AMOUNT).withForeignCancelExists(false));

			assertThat(decision.action()).isEqualTo(RefundRetryDecision.Action.SEND);
		}

		@DisplayName("보낸 취소의 답에 이 환불의 결제사 취소가 있으면 그 취소로 완료한다")
		@Test
		void decideOnRetryAnswer_whenSucceeded_succeeds() {
			RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryAnswer(PgCancelAnswer.succeeded(CANCELS));

			assertThat(decision.action()).isEqualTo(RefundRetryDecision.Action.SUCCEED);
			assertThat(decision.cancels()).isEqualTo(CANCELS);
		}

		@DisplayName("완료되지 않은 답은 답을 남긴 채 운영자 환불 대상으로 두고, 처리했다는데 이 환불의 취소가 맞지 않는 답만 에러 로그 대상이다")
		@Test
		void decideOnRetryAnswer_whenNotSucceeded_settles() {
			assertThat(RefundRecheckPolicy.decideOnRetryAnswer(
				PgCancelAnswer.notCancelable(RefundReviewCode.PG_REFUND_REJECTED)))
				.extracting(RefundRetryDecision::action, RefundRetryDecision::errorLog)
				.containsExactly(RefundRetryDecision.Action.SETTLE, false);
			assertThat(RefundRecheckPolicy.decideOnRetryAnswer(PgCancelAnswer.amountMismatch()))
				.extracting(RefundRetryDecision::action, RefundRetryDecision::errorLog)
				.containsExactly(RefundRetryDecision.Action.SETTLE, true);
			assertThat(RefundRecheckPolicy.decideOnRetryAnswer(
				PgCancelAnswer.undetermined(RefundPendingAnswer.ANSWER_MISMATCH)))
				.extracting(RefundRetryDecision::action, RefundRetryDecision::errorLog)
				.containsExactly(RefundRetryDecision.Action.SETTLE, true);
			assertThat(RefundRecheckPolicy.decideOnRetryAnswer(
				PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED)))
				.extracting(RefundRetryDecision::action, RefundRetryDecision::errorLog)
				.containsExactly(RefundRetryDecision.Action.SETTLE, false);
		}
	}
}
