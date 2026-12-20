package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.PaymentContention;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.ApprovalRequestPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;

/**
 * 회원이 결제창 인증을 마치고 승인을 요청했다. 요청을 판정하고, 결제사에 승인을 보내고, 그 답을 반영한 뒤 시도의
 * 바깥에 보이는 상태를 돌려준다.
 *
 * <p>트랜잭션을 열지 않는다. 결제사 호출이 트랜잭션 안에 있으면 행 락을 쥔 채 외부 응답을 기다리게 되고, 전이의
 * 낙관 락 충돌도 트랜잭션 밖에서 받아야 다시 판정할 수 있다.
 *
 * <p>경합에 진 요청은 처음부터 다시 판정해 이긴 쪽이 커밋한 상태로 계약의 답을 받는다. 결제사를 부르기 전에
 * 끝내 판정하지 못하면 서버 오류로 답하고, 부른 뒤에 답을 반영하지 못하면 시도를 확인 중으로 둔 채 지금 상태로
 * 답한다 — 결제사가 이미 답을 줬는데 실패로 답하면 회원이 결제가 안 된 줄 알고 다시 결제한다.
 */
@Component
@RequiredArgsConstructor
public class ApprovePaymentUseCase {

	private final PaymentRepository paymentRepository;
	private final OrderRepository orderRepository;
	private final OrderPaymentDeadline orderPaymentDeadline;
	private final PaymentService paymentService;
	private final PgCallGuard pgCallGuard;
	private final SendApprovalUseCase sendApprovalUseCase;
	private final ResolveLookupUseCase resolveLookupUseCase;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/**
	 * @param pgPaymentKey 결제창 인증 뒤 결제사가 준 결제 키
	 * @param windowAmount 결제창 금액
	 */
	public PaymentView approve(Long memberId, String paymentNumber, String pgPaymentKey, long windowAmount) {
		// 형식이 다른 번호, 없는 번호, 남의 번호는 모두 같은 결제 없음이다. 다르게 답하면 남의 결제가 있다는
		// 것이 드러난다.
		if (!Payment.isPaymentNumberFormat(paymentNumber)) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND);
		}

		Prepared prepared = contentionRetry.run("승인 요청",
			() -> prepare(memberId, paymentNumber, pgPaymentKey, windowAmount),
			PaymentContention::isLoss, PaymentContention::exhausted);
		if (prepared.calling() != null) {
			callAndReflect(prepared.calling(), prepared.permit(), windowAmount);
		}
		return currentView(memberId, paymentNumber);
	}

	/**
	 * 요청을 판정하고 결제사를 부르기 직전까지 간다. 여기서 경합에 지면 결제사를 부르지 않고 이 판정을 처음부터
	 * 다시 한다.
	 */
	private Prepared prepare(Long memberId, String paymentNumber, String pgPaymentKey, long windowAmount) {
		Payment attempt = paymentRepository.findByPaymentNumberAndMemberId(paymentNumber, memberId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		Order order = orderOf(attempt);
		boolean awaitingResult = paymentRepository.findActiveByOrderId(order.getId())
			.filter(active -> active.getStatus().isPending())
			.isPresent();
		boolean unpayable = order.isUnpayable(LocalDateTime.now(clock), orderPaymentDeadline, awaitingResult);

		switch (ApprovalRequestPolicy.decide(attempt, unpayable)) {
			case CURRENT_STATE -> {
				return Prepared.answered();
			}
			case NOT_PAYABLE -> throw new PaymentException(PaymentErrorCode.ORDER_NOT_PAYABLE);
			case ATTEMPT_CLOSED -> throw new PaymentException(PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
			case PROCEED -> {
			}
		}

		if (paymentService.failBeforeCall(
			attempt.getId(), windowAmount, order.getTotalPrice(), LocalDateTime.now(clock))) {
			return Prepared.answered();
		}

		// 결제창 금액까지 본 뒤에 묻는다. 결제사가 멈춘 동안에도 결제사를 부를 일이 없는 요청은 제 답을 받는다.
		PgCallPermit permit = pgCallGuard.tryAcquire()
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE));
		try {
			Payment calling = paymentService.markInProgress(attempt.getId(), pgPaymentKey, LocalDateTime.now(clock));
			return new Prepared(calling, permit);
		} catch (RuntimeException ex) {
			// 부르지 않고 끝나는 허락은 돌려준다. 남으면 반열림 서킷의 시험 호출 결과가 다 모이지 않는다.
			permit.release();
			throw ex;
		}
	}

	/**
	 * 승인을 보내고 답을 반영한다. 답으로 결과를 판단할 수 없으면 그 자리에서 한 번 다시 확인한다. 답을 받지 못했으면
	 * 다시 확인하지 않고 대사에 맡긴다.
	 *
	 * <p>부른 결과는 답을 반영하기 전에 서킷에 알린다. 다시 확인이 서킷의 허락을 새로 받기 때문이다.
	 */
	private void callAndReflect(Payment calling, PgCallPermit permit, long windowAmount) {
		Optional<SendApprovalUseCase.Sent> sent;
		try {
			sent = sendApprovalUseCase.send(calling, windowAmount, PgCallSource.MEMBER_REQUEST);
			sent.ifPresent(answered -> permit.complete(answered.result().gatewayFault()));
		} finally {
			permit.release();
		}
		if (sent.isEmpty()) {
			return;
		}

		sendApprovalUseCase.reflect(sent.get());

		// 결과 불명을 커밋하지 못했어도 다시 확인한다. 시도는 확인 중이라 다시 확인한 답으로 끝나고, 처음 답의
		// 거절 사유는 버려진다.
		PgApproveResult result = sent.get().result();
		if (result.outcome() == PgApproveResult.Outcome.UNDETERMINED && result.answered()) {
			resolveLookupUseCase.resolve(calling.getId(), calling.getPgPaymentKey(), PgCallSource.MEMBER_REQUEST);
		}
	}

	/**
	 * 시도와 주문을 다시 읽어 바깥에 보이는 상태를 만든다. 결제할 수 없는지는 결제 대기의 보이는 상태에만
	 * 쓰이고, 결제 대기는 그 주문의 활성 시도라 확인 중인 시도가 따로 없다.
	 */
	private PaymentView currentView(Long memberId, String paymentNumber) {
		Payment payment = paymentRepository.findByPaymentNumberAndMemberId(paymentNumber, memberId)
			.orElseThrow(() -> new IllegalStateException("승인 요청한 시도가 없다 paymentNumber=" + paymentNumber));
		boolean unpayable = orderOf(payment).isUnpayable(LocalDateTime.now(clock), orderPaymentDeadline, false);
		return PaymentView.of(payment, unpayable);
	}

	private Order orderOf(Payment payment) {
		return orderRepository.findById(payment.getOrderId())
			.orElseThrow(() -> new IllegalStateException("결제 시도의 주문이 없다 paymentId=" + payment.getId()));
	}

	/**
	 * 판정의 결과. 결제사를 부를 시도와 그 허락이 있거나, 지금 상태로 답할 것이 정해졌다.
	 */
	private record Prepared(Payment calling, PgCallPermit permit) {

		private static Prepared answered() {
			return new Prepared(null, null);
		}
	}
}
