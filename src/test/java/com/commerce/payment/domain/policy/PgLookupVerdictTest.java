package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgMethod;

class PgLookupVerdictTest {

	private static final String PAYMENT_NUMBER = "PAY-1";
	private static final String OTHER_PAYMENT_NUMBER = "PAY-OTHER";
	private static final int AMOUNT = 10_000;
	private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final LocalDateTime SENT_AT = REQUESTED_AT.plusMinutes(1);

	private static PgApproval approval(String paymentNumber) {
		return PgApproval.of(paymentNumber, "tgen_1", AMOUNT, PgMethod.CARD, "tx-1");
	}

	private static Payment ready() {
		return Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", AMOUNT);
	}

	private static Payment inProgress() {
		Payment payment = ready();
		payment.markInProgress("tgen_sent", REQUESTED_AT);
		return payment;
	}

	private static Payment unknown(boolean rejectedWithoutReason) {
		Payment payment = inProgress();
		payment.markUnknown(rejectedWithoutReason, null);
		return payment;
	}

	private static Payment paymentIn(PaymentStatus status) {
		return switch (status) {
			case READY -> ready();
			case IN_PROGRESS -> inProgress();
			case UNKNOWN -> unknown(true);
			case SUCCEEDED -> {
				Payment payment = inProgress();
				payment.succeed(approval(PAYMENT_NUMBER));
				yield payment;
			}
			case FAILED -> {
				Payment payment = inProgress();
				payment.decline("거절");
				yield payment;
			}
			case REJECTED -> {
				Payment payment = inProgress();
				payment.reject(PaymentCloseCode.AMOUNT_MISMATCH, approval(PAYMENT_NUMBER));
				yield payment;
			}
			case EXPIRED -> {
				Payment payment = ready();
				payment.expire(PaymentCloseCode.SUPERSEDED);
				yield payment;
			}
		};
	}

	@Nested
	@DisplayName("승인됨")
	class Approved {

		@DisplayName("이 결제 번호의 승인이면 시도 상태와 상관없이 승인 확정으로 넘긴다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(PaymentStatus.class)
		void decide_whenOwnApproval_confirmsRegardlessOfStatus(PaymentStatus status) {
			PgLookupAction action = PgLookupVerdict.decide(paymentIn(status),
				PgLookupAnswer.approved(approval(PAYMENT_NUMBER), null, false), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.CONFIRM_APPROVAL);
		}

		@DisplayName("다른 결제 번호의 승인이면 확인 중인 시도는 그 번호의 확정과 함께 실패로 끝낸다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void decide_whenOtherApprovalAndPending_confirmsOtherAndFails(PaymentStatus status) {
			PgLookupAction action = PgLookupVerdict.decide(paymentIn(status),
				PgLookupAnswer.approved(approval(OTHER_PAYMENT_NUMBER), null, false), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.CONFIRM_OTHER_AND_FAIL);
		}

		@DisplayName("다른 결제 번호의 승인이어도 확인 중이 아닌 시도면 아무것도 하지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void decide_whenOtherApprovalAndNotPending_doesNothing(PaymentStatus status) {
			PgLookupAction action = PgLookupVerdict.decide(paymentIn(status),
				PgLookupAnswer.approved(approval(OTHER_PAYMENT_NUMBER), null, false), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}
	}

	@Nested
	@DisplayName("더는 승인될 수 없음")
	class NotApprovable {

		@DisplayName("이 시도의 결제 번호면 바로 실패 코드로 끝낸다")
		@Test
		void decide_whenOwnNumber_failsDeclined() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(false),
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.FAIL_DECLINED);
			assertThat(action.closeCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
		}

		@DisplayName("다른 결제 번호면 결제 키가 다른 번호의 것이라 끝낸다")
		@Test
		void decide_whenOtherNumber_failsKeyMismatch() {
			PgLookupAction action = PgLookupVerdict.decide(inProgress(),
				PgLookupAnswer.notApprovable(OTHER_PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.FAIL_KEY_MISMATCH);
			assertThat(action.closeCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
		}

		@DisplayName("확인 중이 아닌 시도면 아무것도 하지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void decide_whenNotPending_doesNothing(PaymentStatus status) {
			PgLookupAction action = PgLookupVerdict.decide(paymentIn(status),
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}
	}

	@Nested
	@DisplayName("끝나지 않음")
	class NotFinished {

		@DisplayName("이유 없는 거절 뒤 결제 번호가 보낸 것과 다르면 결제 키가 다른 번호의 것이라 끝낸다")
		@Test
		void decide_whenRejectedWithoutReasonAndNumberDiffers_failsKeyMismatch() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(true),
				PgLookupAnswer.notFinished(OTHER_PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.FAIL_KEY_MISMATCH);
		}

		@DisplayName("이유 없는 거절 뒤 금액이 보낸 것과 다르면 결제 키가 다른 번호의 것이라 끝낸다")
		@Test
		void decide_whenRejectedWithoutReasonAndAmountDiffers_failsKeyMismatch() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(true),
				PgLookupAnswer.notFinished(PAYMENT_NUMBER, AMOUNT + 1, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.FAIL_KEY_MISMATCH);
		}

		@DisplayName("이유 없는 거절 뒤라도 번호와 금액이 보낸 것과 같으면 확인 중으로 둔다")
		@Test
		void decide_whenRejectedWithoutReasonAndSame_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(true),
				PgLookupAnswer.notFinished(PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}

		@DisplayName("이유 없는 거절이 아니면 번호나 금액이 달라도 확인 중으로 둔다")
		@Test
		void decide_whenNotRejectedWithoutReason_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(false),
				PgLookupAnswer.notFinished(OTHER_PAYMENT_NUMBER, AMOUNT + 1, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}

		@DisplayName("답에 금액이 없으면 다르다고 보지 않아 확인 중으로 둔다")
		@Test
		void decide_whenAmountMissing_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(true),
				PgLookupAnswer.notFinished(PAYMENT_NUMBER, null, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}
	}

	@Nested
	@DisplayName("승인 전")
	class AwaitingApproval {

		@DisplayName("시도 상태와 번호·금액이 어떻든 끝나지 않음과 같게 판정한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(PaymentStatus.class)
		void decide_whenAwaitingApproval_matchesNotFinished(PaymentStatus status) {
			for (String number : List.of(PAYMENT_NUMBER, OTHER_PAYMENT_NUMBER)) {
				for (Integer amount : Arrays.asList(AMOUNT, AMOUNT + 1, null)) {
					assertThat(PgLookupVerdict.decide(paymentIn(status),
						PgLookupAnswer.awaitingApproval(number, amount, null), SENT_AT))
						.as("number=%s amount=%s", number, amount)
						.isEqualTo(PgLookupVerdict.decide(paymentIn(status),
							PgLookupAnswer.notFinished(number, amount, null), SENT_AT));
				}
			}
		}

		@DisplayName("이유 없는 거절 뒤 금액이 보낸 것과 다르면 결제 키가 다른 번호의 것이라 끝낸다")
		@Test
		void decide_whenRejectedWithoutReasonAndAmountDiffers_failsKeyMismatch() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(true),
				PgLookupAnswer.awaitingApproval(PAYMENT_NUMBER, AMOUNT + 1, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.FAIL_KEY_MISMATCH);
		}

		@DisplayName("이유 없는 거절이 아니면 확인 중으로 둔다")
		@Test
		void decide_whenNotRejectedWithoutReason_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(inProgress(),
				PgLookupAnswer.awaitingApproval(PAYMENT_NUMBER, AMOUNT, null), SENT_AT);

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}
	}

	@Nested
	@DisplayName("그런 결제 없음")
	class NotFound {

		@DisplayName("승인 요청 시각부터 10분이 지난 뒤 보낸 다시 확인이면 실패로 끝낸다")
		@Test
		void decide_whenSentAfterTenMinutes_failsNotFound() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(false), PgLookupAnswer.notFound(),
				REQUESTED_AT.plusMinutes(10).plusNanos(1_000));

			assertThat(action).isEqualTo(PgLookupAction.FAIL_NOT_FOUND);
			assertThat(action.closeCode()).isEqualTo(PaymentCloseCode.PG_PAYMENT_NOT_FOUND);
		}

		@DisplayName("정확히 10분에 보낸 다시 확인이면 확인 중으로 둔다")
		@Test
		void decide_whenSentAtExactlyTenMinutes_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(unknown(false), PgLookupAnswer.notFound(),
				REQUESTED_AT.plusMinutes(10));

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}

		@DisplayName("10분 전에 보낸 다시 확인이면 확인 중으로 둔다")
		@Test
		void decide_whenSentBeforeTenMinutes_keepsPending() {
			PgLookupAction action = PgLookupVerdict.decide(inProgress(), PgLookupAnswer.notFound(),
				REQUESTED_AT.plusMinutes(10).minusNanos(1_000));

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}

		@DisplayName("확인 중이 아닌 시도면 10분이 지났어도 아무것도 하지 않는다")
		@Test
		void decide_whenNotPending_doesNothing() {
			Payment failed = inProgress();
			failed.decline("거절");

			PgLookupAction action = PgLookupVerdict.decide(failed, PgLookupAnswer.notFound(),
				REQUESTED_AT.plusHours(1));

			assertThat(action).isEqualTo(PgLookupAction.NONE);
		}
	}

	@DisplayName("결제사가 답하지 않으면 시도 상태와 상관없이 확인 중으로 둔다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(PaymentStatus.class)
	void decide_whenUnanswered_doesNothing(PaymentStatus status) {
		PgLookupAction action = PgLookupVerdict.decide(paymentIn(status), PgLookupAnswer.unanswered(),
			REQUESTED_AT.plusHours(1));

		assertThat(action).isEqualTo(PgLookupAction.NONE);
	}
}
