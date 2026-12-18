package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.outbox.stock.application.dto.StockRestoreOutboxCreateCommand;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxCreateService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.repository.PaymentRepository;

@ExtendWith(MockitoExtension.class)
class ExpireOrderServiceTest {

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private PaymentRepository paymentRepository;

	@Mock
	private StockRestoreOutboxCreateService stockRestoreOutboxCreateService;

	private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 5, 6, 9, 0);

	/** 결제 기한 60분이 지난 시각 */
	private static final LocalDateTime PAST_DEADLINE = CREATED_AT.plusMinutes(60);

	private ExpireOrderService expireOrderService;

	@BeforeEach
	void setUp() {
		expireOrderService = new ExpireOrderService(orderRepository, paymentRepository,
			stockRestoreOutboxCreateService, new OrderPaymentDeadline(Duration.ofMinutes(60)));
	}

	@DisplayName("결제가 걸리지 않은 만료 주문을 취소하고 재고 복구 outbox 이벤트를 저장한다")
	@Test
	void expireOrder_whenExpired_cancelOrderAndSaveOutbox() {
		// given
		Order order = createOrderWithItem();
		LocalDateTime requestedAt = PAST_DEADLINE;

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), requestedAt);

		// then
		assertThat(expired).isTrue();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should()
			.createOutboxEvent(org.mockito.ArgumentMatchers.argThat(command ->
				command.getOrderId().equals(order.getId())
					&& command.getItems().size() == 1
					&& command.getItems().getFirst().getProductId().equals(1L)
					&& command.getItems().getFirst().getQuantity() == 2
					&& command.getRequestedAt().equals(requestedAt)
			));
	}

	@DisplayName("승인을 아직 부르지 않은 결제가 걸려 있으면 그 결제를 주문 만료로 종결하고 주문을 취소한다")
	@Test
	void expireOrder_whenPaymentWaitsForApprovalCall_closesPaymentAndCancelsOrder() {
		// given
		Order order = createOrderWithItem();
		Payment payment = startedPayment(order);
		LocalDateTime requestedAt = PAST_DEADLINE;

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(order.getId())).willReturn(Optional.of(payment));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), requestedAt);

		// then
		assertThat(expired).isTrue();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		assertThat(payment.getActiveOrderKey()).isNull();
		then(paymentRepository).should().save(payment);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(stockRestoreOutboxCreateService).should().createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("승인 호출 중인 결제가 걸려 있으면 주문을 만료하지 않고 결제도 그대로 둔다")
	@Test
	void expireOrder_whenPaymentApprovalInProgress_leavesOrderAndPayment() {
		// given
		Order order = createOrderWithItem();
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-payment-1", LocalDateTime.of(2026, 5, 6, 9, 0));
		LocalDateTime requestedAt = PAST_DEADLINE;

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(order.getId())).willReturn(Optional.of(payment));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), requestedAt);

		// then
		assertThat(expired).isFalse();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("승인이 성공한 결제가 걸린 결제완료 주문은 오류 없이 멈추고 아무것도 바꾸지 않는다")
	@Test
	void expireOrder_whenPaymentSucceeded_stopsWithoutError() {
		// given
		Order order = createOrderWithItem();
		ReflectionTestUtils.setField(order, "status", OrderStatus.PAID);
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-payment-1", LocalDateTime.of(2026, 5, 6, 9, 0));
		payment.succeed(approvalOf(payment, payment.getAmount(), "pg-tx-1"));
		LocalDateTime requestedAt = PAST_DEADLINE;

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(order.getId())).willReturn(Optional.of(payment));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), requestedAt);

		// then
		assertThat(expired).isFalse();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("만료 시점 1초 전이면 승인 전 결제가 걸려 있어도 주문과 결제를 바꾸지 않는다")
	@Test
	void expireOrder_whenBeforeDeadline_leavesOrderAndPayment() {
		// given
		Order order = createOrderWithItem();
		Payment payment = startedPayment(order);

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(order.getId())).willReturn(Optional.of(payment));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), PAST_DEADLINE.minusSeconds(1));

		// then
		assertThat(expired).isFalse();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("승인 전 결제 없이 결과를 모르는 결제만 걸린 만료 주문은 취소하지 않는다")
	@Test
	void expireOrder_whenOnlyUnknownPayment_leavesOrderAndPayment() {
		// given
		Order order = createOrderWithItem();
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-payment-1", CREATED_AT.plusMinutes(1));
		payment.markUnknown(false, null);

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(order.getId())).willReturn(Optional.of(payment));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), PAST_DEADLINE);

		// then
		assertThat(expired).isFalse();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("주문이 존재하지 않으면 만료 처리에 실패한다")
	@Test
	void expireOrder_whenOrderNotFound_throwException() {
		// given
		LocalDateTime requestedAt = PAST_DEADLINE;
		given(orderRepository.findByIdForUpdate(100L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> expireOrderService.expireOrder(100L, requestedAt))
			.isInstanceOf(OrderException.class)
			.extracting("errorCode")
			.isEqualTo(OrderErrorCode.ORDER_NOT_FOUND);
	}

	@DisplayName("주문이 이미 취소 상태면 오류 없이 멈추고 재고 복구를 다시 요청하지 않는다")
	@Test
	void expireOrder_whenOrderAlreadyCanceled_doNothing() {
		// given
		Order order = createOrderWithItem();
		LocalDateTime requestedAt = PAST_DEADLINE;
		ReflectionTestUtils.setField(order, "status", OrderStatus.CANCELED);

		given(orderRepository.findByIdForUpdate(order.getId())).willReturn(Optional.of(order));

		// when
		boolean expired = expireOrderService.expireOrder(order.getId(), requestedAt);

		// then
		assertThat(expired).isFalse();
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(paymentRepository).should(never()).save(any(Payment.class));
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(org.mockito.ArgumentMatchers.any(StockRestoreOutboxCreateCommand.class));
	}

	private Payment startedPayment(Order order) {
		return Payment.start(order.getId(), order.getMemberId(), PaymentPg.TOSSPAYMENTS,
			"PK-expire", "IDEM-expire", order.getTotalPrice());
	}

	private Order createOrderWithItem() {
		Order order = directOrder(10L, line(1L, 2, 1000));
		ReflectionTestUtils.setField(order, "id", 100L);
		ReflectionTestUtils.setField(order, "createdAt", CREATED_AT);
		return order;
	}
}
