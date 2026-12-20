package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

class PaymentTest {

	private static final Long ORDER_ID = 100L;
	private static final Long MEMBER_ID = 7L;
	private static final Long PAYMENT_ID = 55L;
	private static final long AMOUNT = 10_000;
	private static final String PAYMENT_NUMBER = "PAY-1";
	private static final String OTHER_PAYMENT_NUMBER = "PAY-OTHER";
	private static final String SENT_PG_PAYMENT_KEY = "tgen_sent";
	private static final String REVEALED_PG_PAYMENT_KEY = "tgen_revealed";
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	private Payment readyPayment() {
		return Payment.start(ORDER_ID, MEMBER_ID, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", AMOUNT);
	}

	private Payment inProgressPayment() {
		Payment payment = readyPayment();
		payment.markInProgress(SENT_PG_PAYMENT_KEY, NOW);
		return payment;
	}

	private Payment unknownPayment() {
		Payment payment = inProgressPayment();
		payment.markUnknown(false, null);
		return payment;
	}

	private Payment succeededPayment() {
		Payment payment = inProgressPayment();
		payment.succeed(approval(PAYMENT_NUMBER, AMOUNT));
		return payment;
	}

	private Payment failedPayment() {
		Payment payment = inProgressPayment();
		payment.decline("한도 초과");
		return payment;
	}

	private Payment rejectedPayment() {
		Payment payment = identified(inProgressPayment(), PAYMENT_ID);
		payment.reject(PaymentCloseCode.AMOUNT_MISMATCH, approval(PAYMENT_NUMBER, AMOUNT + 1));
		return payment;
	}

	private Payment expiredPayment() {
		Payment payment = readyPayment();
		payment.expire(PaymentCloseCode.SUPERSEDED);
		return payment;
	}

	private Payment paymentIn(PaymentStatus status) {
		return switch (status) {
			case READY -> readyPayment();
			case IN_PROGRESS -> inProgressPayment();
			case UNKNOWN -> unknownPayment();
			case SUCCEEDED -> succeededPayment();
			case FAILED -> failedPayment();
			case REJECTED -> rejectedPayment();
			case EXPIRED -> expiredPayment();
		};
	}

	/** 환불은 결제를 식별자로 참조하므로 소유 대조가 성립하려면 저장된 결제처럼 그 값이 있어야 한다 */
	private Payment identified(Payment payment, Long id) {
		ReflectionTestUtils.setField(payment, "id", id);
		return payment;
	}

	private Payment approvedPayment(long approvedAmount) {
		Payment payment = inProgressPayment();
		payment.succeed(approval(PAYMENT_NUMBER, approvedAmount));
		return identified(payment, PAYMENT_ID);
	}

	private static PgApproval approval(String paymentNumber, long approvedAmount) {
		return PgApproval.of(paymentNumber, REVEALED_PG_PAYMENT_KEY, approvedAmount, PgMethod.CARD, "pg-tx-1");
	}

	private static String repeat(char c, int length) {
		return String.valueOf(c).repeat(length);
	}

	/** 전이가 바꾸지 않았다고 답할 때 상태·종결 값·거절 사유가 그대로인지 본다 */
	private static void assertUnchanged(Payment payment, PaymentStatus before, String reasonBefore) {
		assertThat(payment.getStatus()).as("%s", before).isEqualTo(before);
		assertThat(payment.getFailureReason()).as("%s", before).isEqualTo(reasonBefore);
	}

	@DisplayName("결제를 시작하면 결제 대기가 되고 그 자리에서 활성 슬롯을 잡는다")
	@Test
	void start_whenCalled_createsReadyPaymentHoldingActiveSlot() {
		Payment payment = readyPayment();

		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(payment.getPaymentNumber()).isEqualTo(PAYMENT_NUMBER);
		assertThat(payment.getActiveOrderKey()).isEqualTo(ORDER_ID);
		assertThat(payment.getReconcileCount()).isZero();
		assertThat(payment.getRefundOpenedAmount()).isZero();
		assertThat(payment.getRefundSucceededAmount()).isZero();
		assertThat(payment.getApprovedAmount()).isNull();
		assertThat(payment.getPgPaymentKey()).isNull();
		assertThat(payment.isRejectedWithoutReason()).isFalse();
	}

	@Nested
	@DisplayName("대조")
	class Matching {

		@DisplayName("드러난 승인의 결제 번호가 이 시도의 것일 때만 이 시도의 승인이다")
		@Test
		void isApprovalOf_comparesPaymentNumber() {
			Payment payment = readyPayment();

			assertThat(payment.isApprovalOf(approval(PAYMENT_NUMBER, AMOUNT))).isTrue();
			assertThat(payment.isApprovalOf(approval(OTHER_PAYMENT_NUMBER, AMOUNT))).isFalse();
		}

		@DisplayName("다른 주문을 넘기면 이 시도가 그 주문의 것이 아니라고 답한다")
		@Test
		void belongsTo_comparesOrderId() {
			Payment payment = readyPayment();

			assertThat(payment.belongsTo(ORDER_ID)).isTrue();
			assertThat(payment.belongsTo(ORDER_ID + 1)).isFalse();
		}
	}

	@Nested
	@DisplayName("승인 호출 직전")
	class MarkInProgress {

		@DisplayName("결제 대기에서 결제 키와 승인 요청 시각을 담고 확인 중이 된다")
		@Test
		void markInProgress_fromReady_recordsKeyAndRequestedAt() {
			Payment payment = readyPayment();

			payment.markInProgress(SENT_PG_PAYMENT_KEY, NOW);

			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
			assertThat(payment.getPgPaymentKey()).isEqualTo(SENT_PG_PAYMENT_KEY);
			assertThat(payment.getApprovalRequestedAt()).isEqualTo(NOW);
			assertThat(payment.getActiveOrderKey()).isEqualTo(ORDER_ID);
		}

		@DisplayName("결제 대기가 아니면 할 수 없는 전이라 막히고 승인 요청 시각은 처음 값 그대로다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = "READY", mode = EnumSource.Mode.EXCLUDE)
		void markInProgress_whenNotReady_throws(PaymentStatus status) {
			Payment payment = paymentIn(status);
			LocalDateTime before = payment.getApprovalRequestedAt();

			assertThatThrownBy(() -> payment.markInProgress("tgen_again", NOW.plusMinutes(1)))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED.getMessage());
			assertThat(payment.getApprovalRequestedAt()).isEqualTo(before);
		}
	}

	@Nested
	@DisplayName("승인 호출 전 금액 대조")
	class FailBeforeCall {

		@DisplayName("결제창 금액이 주문 금액과 다르면 승인을 보내지 않고 실패로 끝내며 슬롯을 반납한다")
		@Test
		void failBeforeCall_whenAmountsDiffer_failsWithWindowAmountMismatch() {
			Payment payment = readyPayment();

			boolean closed = payment.failBeforeCall(AMOUNT - 1, AMOUNT);

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH);
			assertThat(payment.getActiveOrderKey()).isNull();
			assertThat(payment.getApprovalRequestedAt()).isNull();
		}

		@DisplayName("두 금액이 같으면 바꾸지 않았다고 답한다")
		@Test
		void failBeforeCall_whenAmountsMatch_keepsReady() {
			Payment payment = readyPayment();

			boolean closed = payment.failBeforeCall(AMOUNT, AMOUNT);

			assertThat(closed).isFalse();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
			assertThat(payment.getCloseCode()).isNull();
		}

		@DisplayName("결제 대기가 아니면 할 수 없는 전이라 막힌다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = "READY", mode = EnumSource.Mode.EXCLUDE)
		void failBeforeCall_whenNotReady_throws(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThatThrownBy(() -> payment.failBeforeCall(AMOUNT - 1, AMOUNT))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED.getMessage());
			assertThat(payment.getStatus()).isEqualTo(status);
		}
	}

	@Nested
	@DisplayName("판단할 수 없는 승인 답")
	class MarkUnknown {

		@DisplayName("확인 중이면 결과 불명이 되고 이유 없는 거절 여부와 거절 사유를 담으며 슬롯은 묶여 있다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void markUnknown_whenPending_recordsAnswerAndKeepsSlot(PaymentStatus status) {
			Payment payment = paymentIn(status);

			boolean changed = payment.markUnknown(true, "일시적인 오류입니다");

			assertThat(changed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
			assertThat(payment.isRejectedWithoutReason()).isTrue();
			assertThat(payment.getFailureReason()).isEqualTo("일시적인 오류입니다");
			assertThat(payment.getActiveOrderKey()).isEqualTo(ORDER_ID);
		}

		@DisplayName("이미 결과 불명이면 마지막 답의 값으로 바꾸고, 그 답에 문구가 없으면 담아 둔 거절 사유를 비운다")
		@Test
		void markUnknown_whenAlreadyUnknown_overwritesWithLastAnswer() {
			Payment payment = inProgressPayment();
			payment.markUnknown(true, "첫 답의 문구");

			boolean changed = payment.markUnknown(false, null);

			assertThat(changed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
			assertThat(payment.isRejectedWithoutReason()).isFalse();
			assertThat(payment.getFailureReason()).isNull();
		}

		@DisplayName("확인 중이 아니면 바꾸지 않았다고 답한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void markUnknown_whenNotPending_returnsFalse(PaymentStatus status) {
			Payment payment = paymentIn(status);
			String reasonBefore = payment.getFailureReason();

			boolean changed = payment.markUnknown(true, "일시적인 오류입니다");

			assertThat(changed).isFalse();
			assertUnchanged(payment, status, reasonBefore);
			assertThat(payment.isRejectedWithoutReason()).isFalse();
		}
	}

	@Nested
	@DisplayName("바로 실패")
	class Decline {

		@DisplayName("확인 중이면 거절 사유를 담고 실패로 끝나 슬롯을 반납한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void decline_whenPending_failsWithReason(PaymentStatus status) {
			Payment payment = paymentIn(status);

			boolean closed = payment.decline("카드사에서 거절했습니다");

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
			assertThat(payment.getFailureReason()).isEqualTo("카드사에서 거절했습니다");
			assertThat(payment.getActiveOrderKey()).isNull();
		}

		@DisplayName("확인 중이 아니면 바꾸지 않았다고 답한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void decline_whenNotPending_returnsFalse(PaymentStatus status) {
			Payment payment = paymentIn(status);
			String reasonBefore = payment.getFailureReason();

			boolean closed = payment.decline("카드사에서 거절했습니다");

			assertThat(closed).isFalse();
			assertUnchanged(payment, status, reasonBefore);
		}
	}

	@Nested
	@DisplayName("다시 확인한 답으로 실패")
	class FailByLookup {

		@DisplayName("확인 중이면 실패로 끝나고 종결 코드와 상세가 남는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void failByLookup_whenPending_fails(PaymentStatus status) {
			Payment payment = paymentIn(status);

			boolean closed = payment.failByLookup(PaymentCloseCode.PG_DECLINED,
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, null), "ABORTED");

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
			assertThat(payment.getCloseDetail()).isEqualTo("ABORTED");
			assertThat(payment.getActiveOrderKey()).isNull();
		}

		@DisplayName("확인 중이 아니면 바꾸지 않았다고 답한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void failByLookup_whenNotPending_returnsFalse(PaymentStatus status) {
			Payment payment = paymentIn(status);
			String reasonBefore = payment.getFailureReason();

			boolean closed = payment.failByLookup(PaymentCloseCode.PG_DECLINED,
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, "다른 문구"), null);

			assertThat(closed).isFalse();
			assertUnchanged(payment, status, reasonBefore);
		}

		@DisplayName("판단할 수 없는 답의 문구를 담은 시도가 그런 결제 없음으로 실패하면 그 문구가 거절 사유로 남는다")
		@Test
		void failByLookup_whenNotFound_keepsReasonFromApprovalAnswer() {
			Payment payment = inProgressPayment();
			payment.markUnknown(false, "승인 가능 시간이 지났습니다");

			payment.failByLookup(PaymentCloseCode.PG_PAYMENT_NOT_FOUND, PgLookupAnswer.notFound(), null);

			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.PG_PAYMENT_NOT_FOUND);
			assertThat(payment.getFailureReason()).isEqualTo("승인 가능 시간이 지났습니다");
			assertThat(payment.visibleState(false).failureReason()).isEqualTo("승인 가능 시간이 지났습니다");
		}

		@DisplayName("답의 결제 번호가 다른 번호면 승인 답에서 담아 둔 문구도 비운다")
		@Test
		void failByLookup_whenAnswerIsOfAnotherNumber_clearsReason() {
			Payment payment = inProgressPayment();
			payment.markUnknown(true, "승인 가능 시간이 지났습니다");

			payment.failByLookup(PaymentCloseCode.PAYMENT_KEY_MISMATCH,
				PgLookupAnswer.notApprovable(OTHER_PAYMENT_NUMBER, AMOUNT, "남의 결제 문구"), null);

			assertThat(payment.getFailureReason()).isNull();
		}

		@DisplayName("담아 둔 문구가 없고 답의 결제 번호가 이 시도의 것이면 답의 실패 문구를 담는다")
		@Test
		void failByLookup_whenOwnAnswerAndNoReason_takesFailureMessage() {
			Payment payment = unknownPayment();

			payment.failByLookup(PaymentCloseCode.PG_DECLINED,
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, "결제가 취소됐습니다"), null);

			assertThat(payment.getFailureReason()).isEqualTo("결제가 취소됐습니다");
		}

		@DisplayName("담아 둔 문구가 있으면 이 시도의 답이어도 그 문구가 거절 사유다")
		@Test
		void failByLookup_whenOwnAnswerAndReasonExists_keepsReason() {
			Payment payment = inProgressPayment();
			payment.markUnknown(false, "승인 가능 시간이 지났습니다");

			payment.failByLookup(PaymentCloseCode.PG_DECLINED,
				PgLookupAnswer.notApprovable(PAYMENT_NUMBER, AMOUNT, "결제가 취소됐습니다"), null);

			assertThat(payment.getFailureReason()).isEqualTo("승인 가능 시간이 지났습니다");
		}

		@DisplayName("실패가 아닌 종결 코드로는 실패로 끝낼 수 없다")
		@Test
		void failByLookup_withCloseCodeOfAnotherStatus_throws() {
			Payment payment = unknownPayment();

			assertThatThrownBy(() -> payment.failByLookup(PaymentCloseCode.ORDER_EXPIRED,
				PgLookupAnswer.notFound(), null))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_CLOSE_CODE_NOT_ALLOWED.getMessage());
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		}
	}

	@Nested
	@DisplayName("다른 결제 번호의 것으로 드러난 결제 키")
	class FailByRevealedOther {

		@DisplayName("확인 중이면 실패로 끝나고 보낸 결제 키는 그대로이며 드러난 값이 상세에 남고 거절 사유는 비운다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void failByRevealedOther_whenPending_failsWithKeyMismatch(PaymentStatus status) {
			Payment payment = paymentIn(status);
			ReflectionTestUtils.setField(payment, "failureReason", "앞서 담은 문구");

			boolean closed = payment.failByRevealedOther(approval(OTHER_PAYMENT_NUMBER, AMOUNT));

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
			assertThat(payment.getPgPaymentKey()).isEqualTo(SENT_PG_PAYMENT_KEY);
			assertThat(payment.getCloseDetail()).contains(OTHER_PAYMENT_NUMBER, REVEALED_PG_PAYMENT_KEY);
			assertThat(payment.getFailureReason()).isNull();
			assertThat(payment.getApprovedAmount()).isNull();
		}

		@DisplayName("확인 중이 아니면 바꾸지 않았다고 답한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void failByRevealedOther_whenNotPending_returnsFalse(PaymentStatus status) {
			Payment payment = paymentIn(status);
			String reasonBefore = payment.getFailureReason();

			boolean closed = payment.failByRevealedOther(approval(OTHER_PAYMENT_NUMBER, AMOUNT));

			assertThat(closed).isFalse();
			assertUnchanged(payment, status, reasonBefore);
		}

		@DisplayName("확인 중이 아니면 이 시도의 승인이 와도 결제 번호 대조보다 먼저 바꾸지 않았다고 답한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void failByRevealedOther_whenNotPendingWithOwnApproval_returnsFalseBeforeNumberCheck(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThat(payment.failByRevealedOther(approval(PAYMENT_NUMBER, AMOUNT))).isFalse();
		}

		@DisplayName("드러난 승인이 이 시도의 것이면 부르는 쪽의 결함이라 거부하고 바꾸지 않는다")
		@Test
		void failByRevealedOther_whenApprovalIsOwn_throws() {
			Payment payment = unknownPayment();

			assertThatThrownBy(() -> payment.failByRevealedOther(approval(PAYMENT_NUMBER, AMOUNT)))
				.isInstanceOf(IllegalStateException.class);
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		}
	}

	@Nested
	@DisplayName("완료")
	class Succeed {

		@DisplayName("확인 중이면 드러난 승인의 결제 키·금액·거래 키를 담고 완료되며 슬롯을 계속 쥔다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void succeed_whenPending_recordsApproval(PaymentStatus status) {
			Payment payment = paymentIn(status);
			ReflectionTestUtils.setField(payment, "failureReason", "앞서 담은 문구");

			payment.succeed(approval(PAYMENT_NUMBER, AMOUNT));

			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
			assertThat(payment.getPgPaymentKey()).isEqualTo(REVEALED_PG_PAYMENT_KEY);
			assertThat(payment.getApprovedAmount()).isEqualTo(AMOUNT);
			assertThat(payment.getPgTransactionId()).isEqualTo("pg-tx-1");
			assertThat(payment.getFailureReason()).isNull();
			assertThat(payment.getActiveOrderKey()).isEqualTo(ORDER_ID);
		}

		@DisplayName("드러난 승인이 다른 결제 번호의 것이면 부르는 쪽의 결함이라 거부하고 바꾸지 않는다")
		@Test
		void succeed_whenApprovalIsOfAnotherNumber_throws() {
			Payment payment = unknownPayment();

			assertThatThrownBy(() -> payment.succeed(approval(OTHER_PAYMENT_NUMBER, AMOUNT)))
				.isInstanceOf(IllegalStateException.class);
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
			assertThat(payment.getApprovedAmount()).isNull();
		}

		@DisplayName("확인 중이 아니면 할 수 없는 전이라 막힌다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"}, mode = EnumSource.Mode.EXCLUDE)
		void succeed_whenNotPending_throws(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThatThrownBy(() -> payment.succeed(approval(PAYMENT_NUMBER, AMOUNT)))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED.getMessage());
			assertThat(payment.getStatus()).isEqualTo(status);
		}
	}

	@Nested
	@DisplayName("받아들이지 않음")
	class Reject {

		@DisplayName("완료·받아들이지 않음이 아니면 드러난 승인의 결제 키를 담고 그 승인 금액 전부의 환불을 만든다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"SUCCEEDED", "REJECTED"}, mode = EnumSource.Mode.EXCLUDE)
		void reject_whenNotSettled_storesRevealedKeyAndOpensFullRefund(PaymentStatus status) {
			Payment payment = identified(paymentIn(status), PAYMENT_ID);

			Optional<Refund> refund = payment.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING,
				approval(PAYMENT_NUMBER, 12_000));

			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REJECTED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ATTEMPT_NOT_PENDING);
			// 승인 요청을 받은 적 없는 시도와 다른 결제 키를 쥔 시도도 결제사에서 취소할 키가 남는다.
			assertThat(payment.getPgPaymentKey()).isEqualTo(REVEALED_PG_PAYMENT_KEY);
			assertThat(payment.getApprovedAmount()).isEqualTo(12_000);
			assertThat(payment.getActiveOrderKey()).isNull();
			assertThat(refund).isPresent();
			assertThat(refund.get().getPaymentId()).isEqualTo(PAYMENT_ID);
			assertThat(refund.get().getAmount()).isEqualTo(12_000);
			assertThat(refund.get().getRequester()).isEqualTo(RefundRequester.SYSTEM);
			// 시스템 환불은 사유 값을 키로 써서, 회원 번호를 남기면 같은 회원의 다른 결제끼리 겹친다.
			assertThat(refund.get().getMemberId()).isNull();
			assertThat(refund.get().getReason()).isEqualTo(RefundReason.ATTEMPT_NOT_PENDING);
			assertThat(refund.get().getIdempotencyKey()).isEqualTo(RefundReason.ATTEMPT_NOT_PENDING.name());
			assertThat(payment.getRefundOpenedAmount()).isEqualTo(12_000);
			assertThat(payment.visibleState(false).refundAmount()).isEqualTo(12_000);
		}

		@DisplayName("실패로 끝났던 시도를 받아들이지 않음으로 바꾸면 앞선 실패의 종결 상세를 남기지 않는다")
		@Test
		void reject_whenFailedBefore_clearsPreviousCloseDetail() {
			Payment payment = identified(paymentIn(PaymentStatus.FAILED), PAYMENT_ID);
			ReflectionTestUtils.setField(payment, "closeDetail", "앞선 실패의 상세");

			payment.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING, approval(PAYMENT_NUMBER, AMOUNT));

			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ATTEMPT_NOT_PENDING);
			assertThat(payment.getCloseDetail()).isNull();
		}

		@DisplayName("종결 코드가 그대로 환불 사유가 된다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentCloseCode.class,
			names = {"AMOUNT_MISMATCH", "METHOD_NOT_ALLOWED", "ATTEMPT_NOT_PENDING", "ORDER_NOT_INIT"})
		void reject_withEachRejectedCode_usesItAsRefundReason(PaymentCloseCode closeCode) {
			Payment payment = identified(unknownPayment(), PAYMENT_ID);

			Refund refund = payment.reject(closeCode, approval(PAYMENT_NUMBER, AMOUNT)).orElseThrow();

			assertThat(refund.getReason().name()).isEqualTo(closeCode.name());
		}

		@DisplayName("완료·받아들이지 않음이면 같은 승인이 다시 드러나도 아무것도 바꾸지 않고 환불도 만들지 않는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"SUCCEEDED", "REJECTED"})
		void reject_whenSettled_returnsEmptyAndKeepsPayment(PaymentStatus status) {
			Payment payment = identified(paymentIn(status), PAYMENT_ID);
			long openedBefore = payment.getRefundOpenedAmount();
			Long approvedBefore = payment.getApprovedAmount();

			Optional<Refund> refund = payment.reject(PaymentCloseCode.AMOUNT_MISMATCH,
				approval(PAYMENT_NUMBER, AMOUNT + 5));

			assertThat(refund).isEmpty();
			assertThat(payment.getStatus()).isEqualTo(status);
			assertThat(payment.getRefundOpenedAmount()).isEqualTo(openedBefore);
			assertThat(payment.getApprovedAmount()).isEqualTo(approvedBefore);
		}

		@DisplayName("완료·받아들이지 않음이면 다른 결제 번호의 승인이 와도 결제 번호 대조보다 먼저 빈 값을 돌려준다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"SUCCEEDED", "REJECTED"})
		void reject_whenSettledWithOtherNumber_returnsEmptyBeforeNumberCheck(PaymentStatus status) {
			Payment payment = identified(paymentIn(status), PAYMENT_ID);

			assertThat(payment.reject(PaymentCloseCode.AMOUNT_MISMATCH, approval(OTHER_PAYMENT_NUMBER, AMOUNT)))
				.isEmpty();
		}

		@DisplayName("드러난 승인이 다른 결제 번호의 것이면 부르는 쪽의 결함이라 거부하고 환불을 만들지 않는다")
		@Test
		void reject_whenApprovalIsOfAnotherNumber_throws() {
			Payment payment = identified(unknownPayment(), PAYMENT_ID);

			assertThatThrownBy(() -> payment.reject(PaymentCloseCode.AMOUNT_MISMATCH,
				approval(OTHER_PAYMENT_NUMBER, AMOUNT)))
				.isInstanceOf(IllegalStateException.class);
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
			assertThat(payment.getRefundOpenedAmount()).isZero();
		}

		@DisplayName("받아들이지 않음이 아닌 종결 코드로는 끝낼 수 없다")
		@Test
		void reject_withCloseCodeOfAnotherStatus_throws() {
			Payment payment = identified(unknownPayment(), PAYMENT_ID);

			assertThatThrownBy(() -> payment.reject(PaymentCloseCode.PG_DECLINED, approval(PAYMENT_NUMBER, AMOUNT)))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_CLOSE_CODE_NOT_ALLOWED.getMessage());
		}
	}

	@Nested
	@DisplayName("중단")
	class Expire {

		@DisplayName("승인을 부르지 않은 채 만료되면 활성 슬롯을 반납한다")
		@Test
		void expire_fromReady_releasesActiveSlot() {
			Payment payment = readyPayment();

			payment.expire(PaymentCloseCode.SUPERSEDED);

			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.SUPERSEDED);
			assertThat(payment.getActiveOrderKey()).isNull();
		}

		@DisplayName("결제 대기가 아니면 만료로 종결하지 못한다 — 그 승인이 성공이면 한 주문에 승인이 둘 성립한다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = "READY", mode = EnumSource.Mode.EXCLUDE)
		void expire_whenNotReady_throws(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThatThrownBy(() -> payment.expire(PaymentCloseCode.SUPERSEDED))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED.getMessage());
		}

		@DisplayName("승인을 부르지 않은 결제를 주문 만료로 닫으면 종결 코드만으로 대체 종결과 가려진다")
		@Test
		void tryExpire_fromReady_closesWithDistinctOrderExpiredCode() {
			Payment payment = readyPayment();

			boolean closed = payment.tryExpire(PaymentCloseCode.ORDER_EXPIRED);

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
			assertThat(payment.getActiveOrderKey()).isNull();
		}

		@DisplayName("확인 중·완료인 결제는 던지지 않고 바꾸지 않았다고 답하며 그대로 남는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN", "SUCCEEDED"})
		void tryExpire_whenApprovalAlreadyCalled_returnsFalse(PaymentStatus status) {
			Payment payment = paymentIn(status);

			boolean closed = payment.tryExpire(PaymentCloseCode.ORDER_EXPIRED);

			assertThat(closed).isFalse();
			assertThat(payment.getStatus()).isEqualTo(status);
			assertThat(payment.getCloseCode()).isNull();
			assertThat(payment.getActiveOrderKey()).isEqualTo(ORDER_ID);
		}

		@DisplayName("이미 종결된 결제는 바꾸지 않았다는 답에 섞지 않고 전이 불가로 막는다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"FAILED", "REJECTED", "EXPIRED"})
		void tryExpire_whenAlreadyClosed_throws(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThatThrownBy(() -> payment.tryExpire(PaymentCloseCode.ORDER_EXPIRED))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED.getMessage());
		}

		@DisplayName("만료 종결이 아닌 종결 코드로는 만료 전이를 시도할 수 없다")
		@Test
		void tryExpire_withCloseCodeOfAnotherTerminalStatus_throws() {
			Payment payment = readyPayment();

			assertThatThrownBy(() -> payment.tryExpire(PaymentCloseCode.ORDER_NOT_INIT))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.PAYMENT_CLOSE_CODE_NOT_ALLOWED.getMessage());
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		}
	}

	@Nested
	@DisplayName("바깥에 보이는 상태")
	class Visible {

		@DisplayName("결제 대기는 결제할 수 없는 주문이면 중단으로, 그 밖이면 결제 대기로 보인다")
		@Test
		void visibleState_whenReady_dependsOnOrderPayability() {
			Payment payment = readyPayment();

			assertThat(payment.visibleState(true)).isEqualTo(new VisibleState(VisibleState.Status.EXPIRED, null, null));
			assertThat(payment.visibleState(false)).isEqualTo(new VisibleState(VisibleState.Status.READY, null, null));
		}

		@DisplayName("확인 중은 주문과 상관없이 PENDING으로 보인다")
		@ParameterizedTest(name = "{0}")
		@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
		void visibleState_whenPending_isPending(PaymentStatus status) {
			Payment payment = paymentIn(status);

			assertThat(payment.visibleState(true).status()).isEqualTo(VisibleState.Status.PENDING);
			assertThat(payment.visibleState(false).status()).isEqualTo(VisibleState.Status.PENDING);
		}

		@DisplayName("완료와 중단은 함께 싣는 것 없이 그 상태로 보인다")
		@Test
		void visibleState_whenSucceededOrExpired_carriesNothing() {
			assertThat(succeededPayment().visibleState(true))
				.isEqualTo(new VisibleState(VisibleState.Status.SUCCEEDED, null, null));
			assertThat(expiredPayment().visibleState(false))
				.isEqualTo(new VisibleState(VisibleState.Status.EXPIRED, null, null));
		}

		@DisplayName("실패는 거절 사유가 있으면 함께 싣는다")
		@Test
		void visibleState_whenFailed_carriesFailureReason() {
			assertThat(failedPayment().visibleState(false))
				.isEqualTo(new VisibleState(VisibleState.Status.FAILED, "한도 초과", null));

			Payment withoutReason = readyPayment();
			withoutReason.failBeforeCall(AMOUNT - 1, AMOUNT);
			assertThat(withoutReason.visibleState(false))
				.isEqualTo(new VisibleState(VisibleState.Status.FAILED, null, null));
		}

		@DisplayName("받아들이지 않음은 접수한 환불 금액을 함께 싣는다")
		@Test
		void visibleState_whenRejected_carriesRefundAmount() {
			assertThat(rejectedPayment().visibleState(false))
				.isEqualTo(new VisibleState(VisibleState.Status.REJECTED, null, AMOUNT + 1));
		}
	}

	@Nested
	@DisplayName("결제 번호와 결제 키의 길이")
	class Lengths {

		@DisplayName("200자 결제 키와 510자 거절 사유가 잘리지 않고 담긴다")
		@Test
		void transitions_keepLongestValuesWhole() {
			String longKey = repeat('k', 200);
			String longReason = repeat('r', 510);
			Payment payment = readyPayment();

			payment.markInProgress(longKey, NOW);
			payment.decline(longReason);

			assertThat(payment.getPgPaymentKey()).hasSize(200);
			assertThat(payment.getFailureReason()).hasSize(510);
		}
	}

	@DisplayName("대사가 집을 때마다 회차가 오르고 집은 시각이 남는다")
	@Test
	void recordReconciled_whenCalled_raisesReconcileCountAndStampsPickedAt() {
		Payment payment = inProgressPayment();

		boolean first = payment.recordReconciled(0, NOW.plusMinutes(5));
		boolean second = payment.recordReconciled(1, NOW.plusMinutes(10));

		assertThat(first).isTrue();
		assertThat(second).isTrue();
		assertThat(payment.getReconcileCount()).isEqualTo(2);
		assertThat(payment.getLastReconcileAt()).isEqualTo(NOW.plusMinutes(10));
	}

	@DisplayName("고를 때 본 회차가 이미 바뀌었으면 집지 않는다 — 다른 주기가 먼저 집었다는 뜻이다")
	@Test
	void recordReconciled_whenReconcileCountAlreadyMoved_doesNotPick() {
		Payment payment = inProgressPayment();
		payment.recordReconciled(0, NOW.plusMinutes(5));

		boolean picked = payment.recordReconciled(0, NOW.plusMinutes(10));

		assertThat(picked).isFalse();
		assertThat(payment.getReconcileCount()).isEqualTo(1);
		assertThat(payment.getLastReconcileAt()).isEqualTo(NOW.plusMinutes(5));
	}

	@DisplayName("통지를 보낸 뒤 알린 시각이 남는다")
	@Test
	void recordNotified_whenCalled_stampsNotifiedAt() {
		Payment payment = inProgressPayment();

		payment.recordNotified(NOW.plusHours(1));

		assertThat(payment.getLastNotifyAt()).isEqualTo(NOW.plusHours(1));
	}

	@DisplayName("같은 멱등키로 다시 온 요청이 이 결제를 만든 요청과 같으면 통과한다")
	@Test
	void requireSameRequest_whenOrderAndAmountMatch_passes() {
		Payment payment = readyPayment();

		payment.requireSameRequest(ORDER_ID, 10_000);
	}

	@DisplayName("같은 멱등키에 다른 주문이 실려 오면 앞서 만든 결제를 돌려주지 않고 거절한다")
	@Test
	void requireSameRequest_whenOrderDiffers_throws() {
		Payment payment = readyPayment();

		assertThatThrownBy(() -> payment.requireSameRequest(ORDER_ID + 1, 10_000))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_IDEMPOTENCY_KEY_CONFLICT.getMessage());
	}

	@DisplayName("같은 멱등키에 다른 금액이 실려 오면 앞서 만든 결제를 돌려주지 않고 거절한다")
	@Test
	void requireSameRequest_whenAmountDiffers_throws() {
		Payment payment = readyPayment();

		assertThatThrownBy(() -> payment.requireSameRequest(ORDER_ID, 20_000))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_IDEMPOTENCY_KEY_CONFLICT.getMessage());
	}

	// ── 환불 생성과 한도 판정 ────────────────────────────────────

	@DisplayName("환불을 만들면 결제 행의 돌려주기로 한 금액이 그 금액만큼 오른다")
	@Test
	void openRefund_whenNoExistingRefund_createsRefundAndRaisesTotal() {
		Payment payment = approvedPayment(10_000);

		Refund refund = payment.openRefund(
			Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-refund");

		assertThat(refund.getPaymentId()).isEqualTo(PAYMENT_ID);
		assertThat(refund.getAmount()).isEqualTo(3_000);
		assertThat(refund.getRequester()).isEqualTo(RefundRequester.MEMBER);
		assertThat(refund.getMemberId()).isEqualTo(MEMBER_ID);
		assertThat(refund.getIdempotencyKey()).isEqualTo("IDEM-refund");
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		// 시도 번호를 붙여도 결제사 한도 안에 들도록 길이를 고정한다.
		assertThat(refund.getRefundKey()).startsWith("RF-").hasSize(35);
		// 이 갱신이 없으면 동시에 온 두 요청이 서로를 감지하지 못한다.
		assertThat(payment.getRefundOpenedAmount()).isEqualTo(3_000);
	}

	@DisplayName("한 결제에 환불이 여러 건 쌓이고 각각 다른 사건 키로 구분된다")
	@Test
	void openRefund_whenCalledTwice_stacksRefundsWithDistinctKeys() {
		Payment payment = approvedPayment(10_000);

		Refund first = payment.openRefund(Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");
		Refund second = payment.openRefund(Optional.empty(), MEMBER_ID, 4_000, RefundReason.ORDER_CANCELED, "IDEM-2");

		assertThat(first.getRefundKey()).isNotEqualTo(second.getRefundKey());
		assertThat(payment.getRefundOpenedAmount()).isEqualTo(7_000);
	}

	@DisplayName("남은 한도를 넘는 환불 요청은 거절되고 결제 행의 두 금액도 그대로다")
	@Test
	void openRefund_whenAmountExceedsRemainingLimit_throws() {
		Payment payment = approvedPayment(10_000);
		payment.openRefund(Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		assertThatThrownBy(() ->
			payment.openRefund(Optional.empty(), MEMBER_ID, 8_000, RefundReason.ORDER_CANCELED, "IDEM-2"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_LIMIT_EXCEEDED.getMessage());

		assertThat(payment.getRefundOpenedAmount()).isEqualTo(3_000);
		assertThat(payment.getRefundSucceededAmount()).isZero();
	}

	@DisplayName("전액이 이미 환불된 결제에는 금액이 얼마든 더 환불할 수 없다")
	@Test
	void openRefund_whenFullyRefunded_throws() {
		Payment payment = approvedPayment(10_000);
		payment.openRefund(Optional.empty(), MEMBER_ID, 10_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		assertThatThrownBy(() ->
			payment.openRefund(Optional.empty(), MEMBER_ID, 1, RefundReason.ORDER_CANCELED, "IDEM-2"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_LIMIT_EXCEEDED.getMessage());
	}

	@DisplayName("환불 금액이 0 이하이면 사건이 생기지 않는다")
	@Test
	void openRefund_whenAmountIsNotPositive_throws() {
		Payment payment = approvedPayment(10_000);

		assertThatThrownBy(() ->
			payment.openRefund(Optional.empty(), MEMBER_ID, 0, RefundReason.ORDER_CANCELED, "IDEM-1"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_AMOUNT_INVALID.getMessage());

		assertThat(payment.getRefundOpenedAmount()).isZero();
	}

	@DisplayName("승인 금액이 없는 결제에는 환불을 만들 수 없다")
	@Test
	void openRefund_whenApprovedAmountIsMissing_throws() {
		Payment payment = identified(inProgressPayment(), PAYMENT_ID);

		// 얼마를 돌려줘야 하는지가 정해지지 않았다.
		assertThatThrownBy(() ->
			payment.openRefund(Optional.empty(), MEMBER_ID, 1_000, RefundReason.ORDER_CANCELED, "IDEM-1"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_APPROVED_AMOUNT_MISSING.getMessage());
	}

	@DisplayName("같은 요청 키로 같은 내용이 다시 오면 앞서 만든 사건이 그대로 돌아온다")
	@Test
	void openRefund_whenSameRequestRepeats_returnsExistingWithoutRaisingTotal() {
		Payment payment = approvedPayment(10_000);
		Refund existing = payment.openRefund(Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		Refund again = payment.openRefund(
			Optional.of(existing), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		assertThat(again).isSameAs(existing);
		// 돌려주는 것뿐이라 돌려주기로 한 금액을 다시 더하지 않는다.
		assertThat(payment.getRefundOpenedAmount()).isEqualTo(3_000);
	}

	@DisplayName("같은 요청 키에 금액이 다르면 앞서 만든 사건을 돌려주지 않고 거절한다")
	@Test
	void openRefund_whenSameKeyCarriesDifferentAmount_throws() {
		Payment payment = approvedPayment(10_000);
		Refund existing = payment.openRefund(Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		// 돌려주면 요청한 5,000원 환불이 실행되지 않았는데 성공 응답이 나간다.
		assertThatThrownBy(() ->
			payment.openRefund(Optional.of(existing), MEMBER_ID, 5_000, RefundReason.ORDER_CANCELED, "IDEM-1"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_CONFLICT.getMessage());
	}

	@DisplayName("다른 결제의 환불을 넘겨받으면 그것을 이번 요청의 결과로 돌려주지 않는다")
	@Test
	void openRefund_whenExistingBelongsToAnotherPayment_throws() {
		Payment payment = approvedPayment(10_000);
		Payment other = identified(approvedPayment(10_000), PAYMENT_ID + 1);
		Refund foreign = other.openRefund(Optional.empty(), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1");

		assertThatThrownBy(() ->
			payment.openRefund(Optional.of(foreign), MEMBER_ID, 3_000, RefundReason.ORDER_CANCELED, "IDEM-1"))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_NOT_OWNED_BY_PAYMENT.getMessage());
	}

	@DisplayName("어느 전이를 거치든 상태와 활성 슬롯이 어긋나지 않는다")
	@Test
	void everyTransition_keepsActiveSlotConsistentWithStatus() {
		for (PaymentStatus status : PaymentStatus.values()) {
			assertSlotMatchesStatus(paymentIn(status));
		}
		Payment failedBeforeCall = readyPayment();
		failedBeforeCall.failBeforeCall(AMOUNT - 1, AMOUNT);
		assertSlotMatchesStatus(failedBeforeCall);

		Payment revealedOther = unknownPayment();
		revealedOther.failByRevealedOther(approval(OTHER_PAYMENT_NUMBER, AMOUNT));
		assertSlotMatchesStatus(revealedOther);

		Payment failedByLookup = unknownPayment();
		failedByLookup.failByLookup(PaymentCloseCode.PG_PAYMENT_NOT_FOUND, PgLookupAnswer.notFound(), null);
		assertSlotMatchesStatus(failedByLookup);

		Payment rejectedFromReady = identified(readyPayment(), PAYMENT_ID);
		rejectedFromReady.reject(PaymentCloseCode.ORDER_NOT_INIT, approval(PAYMENT_NUMBER, AMOUNT));
		assertSlotMatchesStatus(rejectedFromReady);
	}

	private void assertSlotMatchesStatus(Payment payment) {
		if (payment.getStatus().holdsActiveSlot()) {
			assertThat(payment.getActiveOrderKey())
				.as("%s 는 활성 슬롯을 쥔다", payment.getStatus())
				.isEqualTo(ORDER_ID);
		} else {
			assertThat(payment.getActiveOrderKey())
				.as("%s 는 활성 슬롯을 반납한다", payment.getStatus())
				.isNull();
		}
	}

	@Nested
	@DisplayName("결제사 취소로 환불 완료")
	class ConfirmRefundByPg {

		private static final long REFUND_AMOUNT = 4_000;
		private static final RefundPostProcessPolicy POLICY = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), 500);
		private static final OffsetDateTime CANCELED_AT = OffsetDateTime.parse("2026-01-01T12:00:01+09:00");

		private Payment payment;
		private Refund refund;
		private RefundBasis basis;

		private void sentRefund() {
			payment = approvedPayment(AMOUNT);
			refund = payment.openRefund(Optional.empty(), MEMBER_ID, REFUND_AMOUNT, RefundReason.ORDER_CANCELED,
				"IDEM-1");
			ReflectionTestUtils.setField(refund, "createdAt", NOW);
			basis = refund.claimForSend(refund.basis(), RefundSendKey.SAME, NOW.plusSeconds(1), POLICY).orElseThrow();
		}

		private PgRefundCancel cancelOf(Refund target, String transactionKey) {
			return new PgRefundCancel(target.getRefundKey(), true, target.getAmount(), transactionKey, CANCELED_AT);
		}

		@DisplayName("이 환불의 결제사 취소면 환불을 완료하고 결제 행의 돌려준 금액을 그만큼 올린다")
		@Test
		void confirmRefundByPg_whenOwnCancel_confirmsAndRaisesSucceededAmount() {
			sentRefund();

			RefundConfirmation result = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), basis, RefundStatus.IN_PROGRESS);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.CONFIRMED);
			assertThat(result.needsErrorLog()).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.getPgTransactionId()).isEqualTo("tx-1");
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(REFUND_AMOUNT);
		}

		@DisplayName("다른 결제의 환불은 반영하지 않는다")
		@Test
		void confirmRefundByPg_whenOtherPaymentsRefund_changesNothing() {
			sentRefund();
			Payment other = identified(inProgressPayment(), PAYMENT_ID + 1);
			other.succeed(approval(PAYMENT_NUMBER, AMOUNT));

			RefundConfirmation result = other.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), basis, RefundStatus.IN_PROGRESS);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.NOT_OWNED);
			assertThat(result.isConfirmed()).isFalse();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(other.getRefundSucceededAmount()).isZero();
		}

		@DisplayName("이미 완료된 환불은 다시 반영하지 않아 돌려준 금액이 환불 하나당 한 번만 오른다")
		@Test
		void confirmRefundByPg_whenAlreadySucceeded_doesNotRaiseAgain() {
			sentRefund();
			payment.confirmRefundByPg(refund, List.of(cancelOf(refund, "tx-1")), basis, RefundStatus.IN_PROGRESS);

			RefundConfirmation again = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), refund.basis(), RefundStatus.SUCCEEDED);
			RefundConfirmation replayed = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), basis, RefundStatus.IN_PROGRESS);

			assertThat(again.outcome()).isEqualTo(RefundConfirmation.Outcome.STALE);
			assertThat(replayed.outcome()).isEqualTo(RefundConfirmation.Outcome.STALE);
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(REFUND_AMOUNT);
		}

		@DisplayName("근거를 만든 뒤 환불이 바뀌었거나 기대 상태가 아니면 반영하지 않는다")
		@Test
		void confirmRefundByPg_whenBasisIsStaleOrStatusUnexpected_changesNothing() {
			sentRefund();
			RefundBasis stale = new RefundBasis(RefundStatus.IN_PROGRESS, 0, 0, NOW, null);

			assertThat(payment.confirmRefundByPg(refund, List.of(cancelOf(refund, "tx-1")), stale,
				RefundStatus.IN_PROGRESS).outcome()).isEqualTo(RefundConfirmation.Outcome.STALE);
			assertThat(payment.confirmRefundByPg(refund, List.of(cancelOf(refund, "tx-1")), basis,
				RefundStatus.UNKNOWN).outcome()).isEqualTo(RefundConfirmation.Outcome.STALE);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(payment.getRefundSucceededAmount()).isZero();
		}

		@DisplayName("항목이 비었거나 다른 환불 키·끝나지 않음·다른 금액·거래 키 없음이 섞이면 반영하지 않는다")
		@Test
		void confirmRefundByPg_whenCancelIsNotThisRefunds_changesNothing() {
			sentRefund();
			String otherKey = "RF-ffffffffffffffffffffffffffffffff";
			List<List<PgRefundCancel>> mismatches = List.of(
				List.of(),
				List.of(new PgRefundCancel(otherKey, true, REFUND_AMOUNT, "tx-1", CANCELED_AT)),
				List.of(new PgRefundCancel(refund.getRefundKey(), false, REFUND_AMOUNT, "tx-1", CANCELED_AT)),
				List.of(new PgRefundCancel(refund.getRefundKey(), true, REFUND_AMOUNT + 1, "tx-1", CANCELED_AT)),
				List.of(new PgRefundCancel(refund.getRefundKey(), true, REFUND_AMOUNT, " ", CANCELED_AT)),
				List.of(new PgRefundCancel(refund.getRefundKey(), true, REFUND_AMOUNT, null, CANCELED_AT)),
				List.of(cancelOf(refund, "tx-1"),
					new PgRefundCancel(otherKey, true, REFUND_AMOUNT, "tx-2", CANCELED_AT)));

			for (List<PgRefundCancel> cancels : mismatches) {
				assertThat(payment.confirmRefundByPg(refund, cancels, basis, RefundStatus.IN_PROGRESS).outcome())
					.as("%s", cancels)
					.isEqualTo(RefundConfirmation.Outcome.CANCELS_MISMATCH);
			}
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.IN_PROGRESS);
			assertThat(payment.getRefundSucceededAmount()).isZero();
		}

		@DisplayName("반영하면 돌려준 금액이 환불 금액 합을 넘게 되면 금액은 올리지 않되 환불은 완료이고 에러 로그 대상이다")
		@Test
		void confirmRefundByPg_whenSucceededAmountWouldExceedOpened_confirmsWithoutRaising() {
			sentRefund();
			// 결제 행 금액 기록이 이미 어긋난 상태를 만든다.
			ReflectionTestUtils.setField(payment, "refundSucceededAmount", REFUND_AMOUNT);

			RefundConfirmation result = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), basis, RefundStatus.IN_PROGRESS);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.CONFIRMED_AMOUNT_NOT_RECORDED);
			assertThat(result.isConfirmed()).isTrue();
			assertThat(result.needsErrorLog()).isTrue();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(REFUND_AMOUNT);
		}

		@DisplayName("결제사 취소가 둘 이상이면 완료와 이중 취소 표시를 남기고 금액은 한 번만 올리며 에러 로그 대상이다")
		@Test
		void confirmRefundByPg_whenDuplicateCancels_confirmsOnceAndFlags() {
			sentRefund();

			RefundConfirmation result = payment.confirmRefundByPg(refund,
				List.of(cancelOf(refund, "tx-1"), cancelOf(refund, "tx-2")), basis, RefundStatus.IN_PROGRESS);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.CONFIRMED);
			assertThat(result.duplicateCancel()).isTrue();
			assertThat(result.needsErrorLog()).isTrue();
			assertThat(refund.isPgDuplicateCancel()).isTrue();
			assertThat(refund.getPgDuplicateDetail()).contains("tx-1", "tx-2");
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(REFUND_AMOUNT);
		}

		@DisplayName("운영자 환불 대상은 운영자 환불이 집은 근거로 완료하고 금액을 올린다")
		@Test
		void confirmRefundByPg_whenManualReviewClaimedForRetry_confirms() {
			sentRefund();
			refund.handOver(basis, NOW.plusHours(1), POLICY);
			RefundBasis claimed = refund.claimRetry(NOW.plusHours(2), POLICY).basis();

			RefundConfirmation result = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), claimed, RefundStatus.MANUAL_REVIEW);

			assertThat(result.isConfirmed()).isTrue();
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(REFUND_AMOUNT);
		}

		@DisplayName("운영자 환불이 집지 않은 운영자 환불 대상은 완료하지 않고 금액도 올리지 않는다")
		@Test
		void confirmRefundByPg_whenManualReviewNotClaimed_isStale() {
			sentRefund();
			refund.handOver(basis, NOW.plusHours(1), POLICY);

			RefundConfirmation result = payment.confirmRefundByPg(
				refund, List.of(cancelOf(refund, "tx-1")), refund.basis(), RefundStatus.MANUAL_REVIEW);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.STALE);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(payment.getRefundSucceededAmount()).isZero();
		}
	}

	@Nested
	@DisplayName("int 상한을 넘는 금액")
	class LargeAmount {

		private static final long LARGE = 2_970_000_000L;
		private static final long TWO_TO_32 = 1L << 32;

		private Payment largeInProgressPayment() {
			Payment payment = Payment.start(ORDER_ID, MEMBER_ID, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", LARGE);
			payment.markInProgress(SENT_PG_PAYMENT_KEY, NOW);
			return identified(payment, PAYMENT_ID);
		}

		private Payment largeApprovedPayment() {
			Payment payment = largeInProgressPayment();
			payment.succeed(approval(PAYMENT_NUMBER, LARGE));
			return payment;
		}

		@DisplayName("결제창 금액이 주문 금액보다 정확히 2의 32제곱 크면 승인을 보내지 않고 실패로 끝낸다")
		@Test
		void failBeforeCall_whenWindowAmountDiffersByTwoToThe32_fails() {
			Payment payment = Payment.start(ORDER_ID, MEMBER_ID, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", LARGE);

			boolean closed = payment.failBeforeCall(LARGE + TWO_TO_32, LARGE);

			assertThat(closed).isTrue();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
			assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH);
		}

		@DisplayName("결제창 금액이 주문 금액과 같으면 int 상한을 넘어도 바꾸지 않는다")
		@Test
		void failBeforeCall_whenWindowAmountEqualsLargeOrderAmount_keepsReady() {
			Payment payment = Payment.start(ORDER_ID, MEMBER_ID, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "IDEM-1", LARGE);

			assertThat(payment.failBeforeCall(LARGE, LARGE)).isFalse();
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		}

		@DisplayName("승인을 받아들이면 int 상한을 넘는 승인 금액이 그대로 남는다")
		@Test
		void succeed_whenApprovedAmountExceedsInt_storesFullAmount() {
			Payment payment = largeApprovedPayment();

			assertThat(payment.getAmount()).isEqualTo(LARGE);
			assertThat(payment.getApprovedAmount()).isEqualTo(LARGE);
			assertThat(payment.remainingRefundableAmount()).isEqualTo(LARGE);
		}

		@DisplayName("정확히 2의 32제곱 큰 금액으로 승인됐으면 결제사가 승인한 금액 그대로 환불이 열리고 상태에도 그 금액이 실린다")
		@Test
		void reject_whenApprovedAmountDiffersByTwoToThe32_opensRefundOfApprovedAmount() {
			Payment payment = largeInProgressPayment();

			Refund refund = payment.reject(PaymentCloseCode.AMOUNT_MISMATCH, approval(PAYMENT_NUMBER, LARGE + TWO_TO_32))
				.orElseThrow();

			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REJECTED);
			assertThat(refund.getAmount()).isEqualTo(LARGE + TWO_TO_32);
			assertThat(payment.getRefundOpenedAmount()).isEqualTo(LARGE + TWO_TO_32);
			assertThat(payment.visibleState(false).refundAmount()).isEqualTo(LARGE + TWO_TO_32);
		}

		@DisplayName("2,500,000,000원 환불 뒤 남은 470,000,000원을 넘는 환불은 한도 초과이고 470,000,000원은 열린다")
		@Test
		void openRefund_whenLargeApprovedAmount_limitsByRemainingAmount() {
			Payment payment = largeApprovedPayment();
			payment.openRefund(Optional.empty(), MEMBER_ID, 2_500_000_000L, RefundReason.ORDER_CANCELED, "IDEM-1");

			assertThatThrownBy(() -> payment.openRefund(
				Optional.empty(), MEMBER_ID, 470_000_001L, RefundReason.ORDER_CANCELED, "IDEM-2"))
				.isInstanceOf(PaymentException.class)
				.hasMessage(PaymentErrorCode.REFUND_LIMIT_EXCEEDED.getMessage());
			Refund last = payment.openRefund(
				Optional.empty(), MEMBER_ID, 470_000_000L, RefundReason.ORDER_CANCELED, "IDEM-3");

			assertThat(last.getAmount()).isEqualTo(470_000_000L);
			assertThat(payment.getRefundOpenedAmount()).isEqualTo(LARGE);
			assertThat(payment.remainingRefundableAmount()).isZero();
		}

		@DisplayName("int 상한을 넘는 환불이 결제사 취소로 완료되면 돌려준 금액이 그 금액만큼 오른다")
		@Test
		void confirmRefundByPg_whenRefundAmountExceedsInt_raisesSucceededAmount() {
			Payment payment = largeApprovedPayment();
			Refund refund = payment.openRefund(
				Optional.empty(), MEMBER_ID, LARGE, RefundReason.ORDER_CANCELED, "IDEM-1");
			ReflectionTestUtils.setField(refund, "createdAt", NOW);
			RefundBasis basis = refund.claimForSend(refund.basis(), RefundSendKey.SAME, NOW.plusSeconds(1),
				new RefundPostProcessPolicy(List.of(Duration.ofSeconds(10)), Duration.ofHours(1), 500)).orElseThrow();
			PgRefundCancel cancel = new PgRefundCancel(refund.getRefundKey(), true, LARGE, "tx-1",
				OffsetDateTime.parse("2026-01-01T12:00:01+09:00"));

			RefundConfirmation result = payment.confirmRefundByPg(refund, List.of(cancel), basis, RefundStatus.IN_PROGRESS);

			assertThat(result.outcome()).isEqualTo(RefundConfirmation.Outcome.CONFIRMED);
			assertThat(payment.getRefundSucceededAmount()).isEqualTo(LARGE);
		}
	}
}
