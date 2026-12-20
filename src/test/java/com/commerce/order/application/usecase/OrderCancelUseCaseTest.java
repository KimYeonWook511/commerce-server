package com.commerce.order.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.exception.CommonException;
import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.service.CancelPaidOrderService;
import com.commerce.order.application.service.CancelPaidOrderService.CancelPaidOrderResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.usecase.SendRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.DuplicateRefundRequestException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

@ExtendWith(MockitoExtension.class)
class OrderCancelUseCaseTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long ORDER_ID = 100L;
	private static final long APPROVED_AMOUNT = 10_000;
	private static final String IDEMPOTENCY_KEY = "cancel-key-1";

	@Mock
	private CancelPaidOrderService cancelPaidOrderService;

	@Mock
	private SendRefundUseCase sendRefundUseCase;

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private PaymentRepository paymentRepository;

	@Mock
	private RefundRepository refundRepository;

	@Mock
	private Payment payment;

	private CancelOrderUseCase cancelOrderUseCase;

	@BeforeEach
	void setUp() {
		cancelOrderUseCase = new CancelOrderUseCase(cancelPaidOrderService, new ContentionRetry(),
			sendRefundUseCase, orderRepository, paymentRepository, refundRepository);
	}

	@DisplayName("결제된 주문을 취소하면 접수를 커밋한 뒤 환불을 보내고 다시 읽은 환불 상태로 답한다")
	@Test
	void cancel_whenPaid_sendsRefundAndAnswersCurrentState() {
		CancelPaidOrderResult canceled = givenPaidOrderCanceled();
		givenCurrentRefundStatus(canceled, RefundStatus.SUCCEEDED);

		OrderCancelResult result = cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		then(sendRefundUseCase).should().sendNow(canceled.refund().getId(), canceled.refund().basis());
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.SUCCEEDED);
		assertThat(result.getRefundedAmount()).isEqualTo(APPROVED_AMOUNT);
		assertThat(result.getRemainingAmount()).isZero();
	}

	@DisplayName("환불을 보내다 예외가 나도 받아들인 취소의 결과로 답한다")
	@Test
	void cancel_whenSendingThrows_stillAnswersAcceptedCancel() {
		CancelPaidOrderResult canceled = givenPaidOrderCanceled();
		givenCurrentRefundStatus(canceled, RefundStatus.READY);
		given(sendRefundUseCase.sendNow(anyLong(), any())).willThrow(new IllegalStateException("보내기 실패"));

		OrderCancelResult result = cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.PENDING);
		assertThat(result.getRefundedAmount()).isEqualTo(APPROVED_AMOUNT);
	}

	@DisplayName("같은 취소 멱등 키로 다시 온 취소는 환불을 다시 보내지 않는다")
	@Test
	void cancel_whenReplayed_doesNotSendRefund() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willReturn(replayedResult(OrderStatus.CANCELED));

		cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		then(sendRefundUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("같은 취소 멱등 키의 환불이 이미 있으면 앞 결과를 돌려준다")
	@Test
	void cancel_whenTransactionReplaysPreviousRefund_returnsPreviousResult() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willReturn(replayedResult(OrderStatus.CANCELED));

		OrderCancelResult result = cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.getRefundStatus()).isEqualTo(OrderCancelRefundStatus.PENDING);
		assertThat(result.getRefundedAmount()).isEqualTo(APPROVED_AMOUNT);
	}

	@DisplayName("주문이 결제완료로 남아 있어도 취소 접수 트랜잭션이 재생을 판정한다")
	@Test
	void cancel_whenOrderStillPaid_stillGoesThroughAcceptanceTransaction() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willReturn(replayedResult(OrderStatus.PAID));

		OrderCancelResult result = cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		assertThat(result.getStatus()).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("취소 가능 판정에 걸린 거부도 흐름을 조립하는 자리를 그대로 지나 회원에게 올라간다")
	@Test
	void cancel_whenCancelPaidOrderServiceRejects_propagatesTheRejection() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new OrderException(OrderErrorCode.ORDER_NOT_CANCELLABLE));

		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode())
				.isEqualTo(OrderErrorCode.ORDER_NOT_CANCELLABLE));
	}

	@DisplayName("결제사 취소로 완료된 환불이면 완료로, 사람이 처리하는 환불이면 진행 중으로 답한다")
	@Test
	void cancel_whenRefundStatusVaries_answersOnlyPendingOrSucceeded() {
		CancelPaidOrderResult succeeded = replayedResult(OrderStatus.CANCELED);
		ReflectionTestUtils.setField(succeeded.refund(), "status", RefundStatus.SUCCEEDED);
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willReturn(succeeded);

		assertThat(cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()).getRefundStatus())
			.isEqualTo(OrderCancelRefundStatus.SUCCEEDED);

		ReflectionTestUtils.setField(succeeded.refund(), "status", RefundStatus.MANUAL_REVIEW);

		assertThat(cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()).getRefundStatus())
			.isEqualTo(OrderCancelRefundStatus.PENDING);
	}

	@DisplayName("멱등키가 없으면 요청 형식 검증으로 거절한다")
	@Test
	void cancel_whenIdempotencyKeyMissing_throws() {
		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, " ", List.of()))
			.isInstanceOf(CommonException.class);
		then(cancelPaidOrderService).shouldHaveNoInteractions();
	}

	@DisplayName("같은 취소 멱등 키의 유일 제약에 지면 처음부터 다시 판정해 그 판정의 답을 돌려준다")
	@Test
	void cancel_whenUniqueConstraintLost_redecides() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new DuplicateRefundRequestException())
			.willReturn(replayedResult(OrderStatus.CANCELED));

		OrderCancelResult result = cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());

		assertThat(result.getRefundedAmount()).isEqualTo(APPROVED_AMOUNT);
		then(cancelPaidOrderService).should(times(2))
			.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());
	}

	@DisplayName("결제 행 낙관 락 충돌에 지면 처음부터 다시 판정해 계약의 거부로 답한다")
	@Test
	void cancel_whenPaymentRowContentionLost_redecidesToContractRejection() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.willThrow(new OrderException(OrderErrorCode.CANCEL_QUANTITY_EXCEEDED));

		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_QUANTITY_EXCEEDED));
	}

	@DisplayName("세 번 모두 지면 마지막에 진 경합으로 원인을 가른 서버 오류로 답한다")
	@Test
	void cancel_whenLosesEveryRound_answersInternalErrorByLastLoss() {
		PaymentException lastLoss = new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new DuplicateRefundRequestException())
			.willThrow(new DuplicateRefundRequestException())
			.willThrow(lastLoss);

		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.isInstanceOfSatisfying(OrderException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_PAYMENT_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
				assertThat(ex.getCause()).isSameAs(lastLoss);
			});
		then(cancelPaidOrderService).should(times(3))
			.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());
	}

	@DisplayName("유일 제약에 세 번 모두 지면 같은 취소 멱등 키의 경합으로 가른 서버 오류로 답한다")
	@Test
	void cancel_whenUniqueConstraintLostEveryRound_answersInternalError() {
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new DuplicateRefundRequestException());

		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.isInstanceOfSatisfying(OrderException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.CANCEL_IDEMPOTENCY_KEY_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
			});
	}

	@DisplayName("중복 키가 아닌 무결성 위반은 다시 판정하지 않고 그대로 올라간다")
	@Test
	void cancel_whenOtherIntegrityViolation_doesNotHideIt() {
		// 유일 제약이 아닌 위반은 adapter가 번역하지 않고 그대로 올려 보낸다. 다시 판정하면 실제 정합성
		// 장애가 가려진다.
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willThrow(new DataIntegrityViolationException("Column 'refund_key' cannot be null"));

		assertThatThrownBy(() -> cancelOrderUseCase.cancel(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.isInstanceOf(DataIntegrityViolationException.class);
		then(cancelPaidOrderService).should(times(1))
			.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of());
	}

	// ── 헬퍼 ──

	private CancelPaidOrderResult givenPaidOrderCanceled() {
		CancelPaidOrderResult canceled = canceledResult();
		given(cancelPaidOrderService.cancelPaidOrder(MEMBER_ID, ORDER_ID, IDEMPOTENCY_KEY, List.of()))
			.willReturn(canceled);
		return canceled;
	}

	/** 보낸 뒤 다시 읽은 환불·주문·결제 */
	private void givenCurrentRefundStatus(CancelPaidOrderResult canceled, RefundStatus status) {
		Refund current = canceledResult().refund();
		ReflectionTestUtils.setField(current, "status", status);
		given(refundRepository.findById(canceled.refund().getId())).willReturn(Optional.of(current));
		given(orderRepository.findById(ORDER_ID)).willReturn(Optional.of(canceled.order()));
		given(paymentRepository.findById(current.getPaymentId())).willReturn(Optional.of(payment));
		given(payment.remainingRefundableAmount()).willReturn(0L);
	}

	/** 트랜잭션이 커밋해 돌려주는 것은 이미 취소된 주문이다 */
	private CancelPaidOrderResult canceledResult() {
		Refund refund = Refund.open(7L, MEMBER_ID, "RF-%032d".formatted(1), RefundRequester.MEMBER, IDEMPOTENCY_KEY,
			APPROVED_AMOUNT, RefundReason.ORDER_CANCELED);
		ReflectionTestUtils.setField(refund, "id", 9L);

		return CancelPaidOrderResult.accepted(order(OrderStatus.CANCELED), refund, 0);
	}

	/** 같은 요청 키의 환불이 이미 있어 트랜잭션이 앞 결과를 그대로 돌려준 경우 */
	private CancelPaidOrderResult replayedResult(OrderStatus orderStatus) {
		CancelPaidOrderResult accepted = canceledResult();
		return CancelPaidOrderResult.replayed(order(orderStatus), accepted.refund(), accepted.remainingAmount());
	}

	private Order order(OrderStatus status) {
		Order order = directOrder(MEMBER_ID, line(1L, 1, 1_000));
		ReflectionTestUtils.setField(order, "id", ORDER_ID);
		ReflectionTestUtils.setField(order, "status", status);
		return order;
	}
}
