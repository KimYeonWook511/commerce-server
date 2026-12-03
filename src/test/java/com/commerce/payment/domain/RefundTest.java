package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

class RefundTest {

	private static final Long PAYMENT_ID = 55L;
	private static final String REFUND_KEY = "RF-0123456789abcdef0123456789abcd";
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	private Refund readyRefund() {
		return Refund.open(PAYMENT_ID, REFUND_KEY, RefundRequester.MEMBER, "IDEM-1", 10_000,
			RefundReason.ORDER_CANCELED);
	}

	@DisplayName("환불 사건을 열면 아직 안 보낸 상태가 되고 시도 번호가 0이다")
	@Test
	void open_whenCalled_createsReadyRefundWithoutAttempt() {
		Refund refund = readyRefund();

		assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		assertThat(refund.getPaymentId()).isEqualTo(PAYMENT_ID);
		assertThat(refund.getAmount()).isEqualTo(10_000);
		assertThat(refund.getReason()).isEqualTo(RefundReason.ORDER_CANCELED);
		assertThat(refund.getAttemptSeq()).isZero();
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
		assertThatThrownBy(() -> refund.requireSameRequest(10_000, RefundReason.ORDER_NOT_PAYABLE))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_CONFLICT.getMessage());
	}

	@DisplayName("환불 금액이 0 이하이면 사건을 열지 못한다")
	@Test
	void open_whenAmountIsNotPositive_throws() {
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, REFUND_KEY, RefundRequester.MEMBER, "IDEM-1", 0,
			RefundReason.ORDER_CANCELED))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_AMOUNT_INVALID.getMessage());
	}

	@DisplayName("요청 멱등키는 요청자를 가리지 않고 있어야 한다 — 비면 DB가 중복을 막지 못한다")
	@Test
	void open_whenIdempotencyKeyIsBlank_throwsForEveryRequester() {
		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, REFUND_KEY, RefundRequester.MEMBER, " ", 10_000,
			RefundReason.ORDER_CANCELED))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_REQUIRED.getMessage());

		assertThatThrownBy(() -> Refund.open(PAYMENT_ID, REFUND_KEY, RefundRequester.SYSTEM, null, 10_000,
			RefundReason.ORDER_NOT_PAYABLE))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_REQUIRED.getMessage());
	}

	@DisplayName("사유는 정해진 값으로만 기록되고 회원 취소와 승인 반려가 그 값으로 구분된다")
	@Test
	void open_whenCreatedByEitherPath_recordsPredefinedReason() {
		Refund memberRefund = readyRefund();
		Refund rejectionRefund = Refund.open(PAYMENT_ID, "RF-ffffffffffffffffffffffffffffffff",
			RefundRequester.SYSTEM, RefundReason.ORDER_NOT_PAYABLE.name(), 10_000,
			RefundReason.ORDER_NOT_PAYABLE);

		assertThat(memberRefund.getReason()).isEqualTo(RefundReason.ORDER_CANCELED);
		assertThat(memberRefund.getRequester()).isEqualTo(RefundRequester.MEMBER);
		assertThat(rejectionRefund.getReason()).isEqualTo(RefundReason.ORDER_NOT_PAYABLE);
		assertThat(rejectionRefund.getRequester()).isEqualTo(RefundRequester.SYSTEM);
	}

	@DisplayName("통지를 보낸 뒤 알린 시각이 남는다")
	@Test
	void recordNotified_whenCalled_stampsNotifiedAt() {
		Refund refund = readyRefund();

		refund.recordNotified(NOW.plusHours(1));

		assertThat(refund.getLastNotifyAt()).isEqualTo(NOW.plusHours(1));
	}
}
