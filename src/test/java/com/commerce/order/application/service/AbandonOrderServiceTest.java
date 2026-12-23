package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.StockChangeReason;

@ExtendWith(MockitoExtension.class)
class AbandonOrderServiceTest {

	private static final Long MEMBER_ID = 10L;
	private static final Long ORDER_ID = 100L;

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private PaymentRepository paymentRepository;

	@Mock
	private IncreaseStockService increaseStockService;

	@InjectMocks
	private AbandonOrderService abandonOrderService;

	@DisplayName("결제 대기 시도를 포기로 닫고 주문을 취소해 DB에 쓴 뒤, 상품 번호 순으로 재고를 늘린다")
	@Test
	void abandon_whenReadyPayment_closesPaymentCancelsOrderThenRestoresStockByProductId() {
		Order order = order();
		Payment payment = readyPayment(order);
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(ORDER_ID)).willReturn(Optional.of(payment));

		OrderAbandonResult result = abandonOrderService.abandon(MEMBER_ID, ORDER_ID);

		assertThat(result).isEqualTo(new OrderAbandonResult(ORDER_ID, OrderStatus.CANCELED));
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
		assertThat(order.getInProgressMemberId()).isNull();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(payment.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_ABANDONED);
		InOrder flow = inOrder(orderRepository, paymentRepository, increaseStockService);
		flow.verify(orderRepository).findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID);
		flow.verify(paymentRepository).findActiveByOrderId(ORDER_ID);
		flow.verify(paymentRepository).saveChecked(payment);
		flow.verify(orderRepository).saveChecked(order);
		flow.verify(increaseStockService).increase(3L, 1, StockChangeReason.ORDER_ABANDONED, ORDER_ID);
		flow.verify(increaseStockService).increase(7L, 2, StockChangeReason.ORDER_ABANDONED, ORDER_ID);
	}

	@DisplayName("결제 시도가 없으면 주문만 취소하고 재고를 늘린다")
	@Test
	void abandon_whenNoPayment_cancelsOrderAndRestoresStock() {
		Order order = order();
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(ORDER_ID)).willReturn(Optional.empty());

		abandonOrderService.abandon(MEMBER_ID, ORDER_ID);

		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(paymentRepository).should(never()).saveChecked(any());
		then(orderRepository).should().saveChecked(order);
		then(increaseStockService).should().increase(7L, 2, StockChangeReason.ORDER_ABANDONED, ORDER_ID);
		then(increaseStockService).should().increase(3L, 1, StockChangeReason.ORDER_ABANDONED, ORDER_ID);
	}

	@DisplayName("없거나 남의 주문이면 결제를 읽지 않고 주문 없음으로 거부한다")
	@Test
	void abandon_whenOrderNotOwned_throwsNotFoundBeforeReadingPayment() {
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.empty());

		assertThatThrownBy(() -> abandonOrderService.abandon(MEMBER_ID, ORDER_ID))
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
		then(paymentRepository).shouldHaveNoInteractions();
		then(increaseStockService).shouldHaveNoInteractions();
	}

	@DisplayName("이미 취소인 주문은 아무것도 저장하지 않고 재고도 늘리지 않은 채 취소를 돌려준다")
	@Test
	void abandon_whenAlreadyCanceled_returnsCanceledWithoutChanges() {
		Order order = order();
		order.cancelBeforePayment();
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(ORDER_ID)).willReturn(Optional.empty());

		OrderAbandonResult result = abandonOrderService.abandon(MEMBER_ID, ORDER_ID);

		assertThat(result).isEqualTo(new OrderAbandonResult(ORDER_ID, OrderStatus.CANCELED));
		then(orderRepository).should(never()).saveChecked(any());
		then(paymentRepository).should(never()).saveChecked(any());
		then(increaseStockService).should(never()).increase(anyLong(), anyInt(), any(), any());
	}

	@DisplayName("확인 중인 결제 시도가 있으면 결제 결과 확인 중으로 거부하고 주문·결제·재고를 바꾸지 않는다")
	@Test
	void abandon_whenPaymentPending_throwsResultPendingWithoutChanges() {
		Order order = order();
		Payment payment = readyPayment(order);
		payment.markInProgress("pk-abandon", LocalDateTime.of(2026, 12, 18, 12, 0));
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(ORDER_ID)).willReturn(Optional.of(payment));

		assertThatThrownBy(() -> abandonOrderService.abandon(MEMBER_ID, ORDER_ID))
			.isInstanceOfSatisfying(OrderException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ABANDON_PAYMENT_RESULT_PENDING));
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		then(orderRepository).should(never()).saveChecked(any());
		then(increaseStockService).shouldHaveNoInteractions();
	}

	@DisplayName("결제 시도 저장이 경합에 지면 주문을 저장하지 않고 재고도 늘리지 않은 채 그 예외를 내보낸다")
	@Test
	void abandon_whenPaymentSaveLosesContention_propagatesWithoutRestoringStock() {
		Order order = order();
		Payment payment = readyPayment(order);
		RuntimeException loss = new RuntimeException("payment version conflict");
		given(orderRepository.findByIdAndMemberIdForUpdate(ORDER_ID, MEMBER_ID)).willReturn(Optional.of(order));
		given(paymentRepository.findActiveByOrderId(ORDER_ID)).willReturn(Optional.of(payment));
		given(paymentRepository.saveChecked(payment)).willThrow(loss);

		assertThatThrownBy(() -> abandonOrderService.abandon(MEMBER_ID, ORDER_ID)).isSameAs(loss);
		then(orderRepository).should(never()).saveChecked(any());
		then(increaseStockService).shouldHaveNoInteractions();
	}

	/** 상품 7번을 먼저, 3번을 뒤에 실은 주문. 재고는 상품 번호 순으로 늘어야 한다 */
	private static Order order() {
		Order order = directOrder(MEMBER_ID, line(7L, 2, 1_000), line(3L, 1, 2_000));
		ReflectionTestUtils.setField(order, "id", ORDER_ID);
		return order;
	}

	private static Payment readyPayment(Order order) {
		return Payment.start(order.getId(), order.getMemberId(), PaymentPg.TOSSPAYMENTS,
			"PAY-abandon", "IDEM-abandon", order.getTotalPrice());
	}
}
