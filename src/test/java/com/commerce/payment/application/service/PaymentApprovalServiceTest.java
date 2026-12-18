package com.commerce.payment.application.service;

import static com.commerce.order.domain.OrderFixture.cartOrder;
import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.port.CartItemSubtractor;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgApprovalFixture;
import com.commerce.payment.domain.policy.ApprovalDecision;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

@ExtendWith(MockitoExtension.class)
class PaymentApprovalServiceTest {

	private static final Long MEMBER_ID = 7L;
	private static final Long ORDER_ID = 10L;
	private static final Long PAYMENT_ID = 20L;
	private static final Long APPLE = 100L;
	private static final Long PEAR = 200L;
	private static final int APPLE_PRICE = 1_000;
	private static final int PEAR_PRICE = 2_000;

	@Mock
	private PaymentRepository paymentRepository;

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private RefundRepository refundRepository;

	@Mock
	private CartItemSubtractor cartItemSubtractor;

	@InjectMocks
	private PaymentApprovalService paymentApprovalService;

	@DisplayName("장바구니 주문의 결제를 완료로 확정하면 주문한 회원의 장바구니에서 상품별 주문 수량을 결제·주문 저장 뒤에 뺀다")
	@Test
	void complete_whenCartOrderCompletes_subtractsOrderedQuantitiesFromBuyersCart() {
		Order order = saved(cartOrder(MEMBER_ID, line(APPLE, 2, APPLE_PRICE), line(PEAR, 3, PEAR_PRICE)));
		Payment payment = inProgress(order);

		ApprovalDecision decision = paymentApprovalService.complete(PAYMENT_ID, ORDER_ID, approvalOf(payment));

		assertThat(decision.type()).isEqualTo(ApprovalDecision.Type.COMPLETE);
		InOrder inOrder = inOrder(paymentRepository, orderRepository, cartItemSubtractor);
		inOrder.verify(paymentRepository).saveChecked(payment);
		inOrder.verify(orderRepository).save(order);
		inOrder.verify(cartItemSubtractor).subtract(MEMBER_ID, Map.of(APPLE, 2, PEAR, 3));
	}

	@DisplayName("바로 주문의 결제를 완료로 확정하면 장바구니를 건드리지 않는다")
	@Test
	void complete_whenDirectOrderCompletes_leavesCart() {
		Order order = saved(directOrder(MEMBER_ID, line(APPLE, 2, APPLE_PRICE)));
		Payment payment = inProgress(order);

		ApprovalDecision decision = paymentApprovalService.complete(PAYMENT_ID, ORDER_ID, approvalOf(payment));

		assertThat(decision.type()).isEqualTo(ApprovalDecision.Type.COMPLETE);
		then(cartItemSubtractor).shouldHaveNoInteractions();
	}

	@DisplayName("이미 완료된 장바구니 주문의 시도에 같은 승인이 다시 드러나면 장바구니에서 다시 빼지 않는다")
	@Test
	void complete_whenCartOrderAttemptAlreadySucceeded_doesNotSubtractAgain() {
		Order order = saved(cartOrder(MEMBER_ID, line(APPLE, 2, APPLE_PRICE)));
		Payment payment = inProgress(order);
		PgApproval approval = approvalOf(payment);
		payment.succeed(approval);
		order.completePayment();

		ApprovalDecision decision = paymentApprovalService.complete(PAYMENT_ID, ORDER_ID, approval);

		assertThat(decision.type()).isEqualTo(ApprovalDecision.Type.NO_CHANGE);
		then(cartItemSubtractor).shouldHaveNoInteractions();
	}

	@DisplayName("장바구니 주문의 승인을 받아들이지 않으면 장바구니를 건드리지 않는다")
	@Test
	void complete_whenCartOrderApprovalRejected_leavesCart() {
		Order order = saved(cartOrder(MEMBER_ID, line(APPLE, 2, APPLE_PRICE)));
		Payment payment = inProgress(order);
		PgApproval otherMethod = PgApproval.of(payment.getPaymentNumber(), payment.getPgPaymentKey(),
			order.getTotalPrice(), PgMethod.OTHER, "tx-1");

		ApprovalDecision decision = paymentApprovalService.complete(PAYMENT_ID, ORDER_ID, otherMethod);

		assertThat(decision.type()).isEqualTo(ApprovalDecision.Type.REJECT);
		then(cartItemSubtractor).shouldHaveNoInteractions();
	}

	@DisplayName("장바구니 빼기가 DB 오류로 실패하면 그 오류를 그대로 내보내 결제 완료 확정도 함께 롤백되게 한다")
	@Test
	void complete_whenSubtractionFails_propagatesFailure() {
		Order order = saved(cartOrder(MEMBER_ID, line(APPLE, 2, APPLE_PRICE)));
		Payment payment = inProgress(order);
		DataAccessResourceFailureException failure = new DataAccessResourceFailureException("장바구니 빼기 실패");
		willThrow(failure).given(cartItemSubtractor).subtract(any(), any());

		assertThatThrownBy(() -> paymentApprovalService.complete(PAYMENT_ID, ORDER_ID, approvalOf(payment)))
			.isSameAs(failure);
	}

	private Order saved(Order order) {
		ReflectionTestUtils.setField(order, "id", ORDER_ID);
		given(orderRepository.findByIdForUpdate(ORDER_ID)).willReturn(Optional.of(order));
		return order;
	}

	private Payment inProgress(Order order) {
		Payment payment = Payment.start(ORDER_ID, MEMBER_ID, PaymentPg.TOSSPAYMENTS,
			"PAY-1", "idem-1", order.getTotalPrice());
		ReflectionTestUtils.setField(payment, "id", PAYMENT_ID);
		payment.markInProgress("pg-key-1", LocalDateTime.now());
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		given(paymentRepository.findById(PAYMENT_ID)).willReturn(Optional.of(payment));
		return payment;
	}

	private static PgApproval approvalOf(Payment payment) {
		return PgApprovalFixture.approvalOf(payment, payment.getAmount(), "tx-1");
	}
}
