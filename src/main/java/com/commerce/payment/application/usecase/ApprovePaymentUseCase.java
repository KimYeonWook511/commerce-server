package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.support.PaymentContention;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.ApprovalRequestPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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
@Slf4j
@Component
@RequiredArgsConstructor
public class ApprovePaymentUseCase {

	private final PaymentRepository paymentRepository;
	private final OrderRepository orderRepository;
	private final OrderPaymentDeadline orderPaymentDeadline;
	private final PaymentService paymentService;
	private final PgCallLogService pgCallLogService;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgCallGuard pgCallGuard;
	private final ResolveLookupUseCase resolveLookupUseCase;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/**
	 * @param pgPaymentKey 결제창 인증 뒤 결제사가 준 결제 키
	 * @param windowAmount 결제창 금액
	 */
	public PaymentView approve(Long memberId, String paymentNumber, String pgPaymentKey, int windowAmount) {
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
	private Prepared prepare(Long memberId, String paymentNumber, String pgPaymentKey, int windowAmount) {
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
	 * 호출 기록을 남기고 결제사를 부른 뒤 답을 반영한다. 호출 기록을 남기지 못하면 부르지 않는다 — 기록 없이
	 * 부르면 응답을 못 받았을 때 요청이 갔는지 되짚을 근거가 없다. 그때 시도는 확인 중으로 남아 대사가 결제
	 * 키로 조회해 끝낸다.
	 */
	private void callAndReflect(Payment calling, PgCallPermit permit, int windowAmount) {
		PgCallLog callLog;
		try {
			callLog = pgCallLogService.startApproveCall(
				calling.getId(), calling.getPaymentNumber(), LocalDateTime.now(clock));
		} catch (RuntimeException ex) {
			permit.release();
			log.error("승인 호출 기록을 남기지 못해 결제사를 부르지 않고 확인 중으로 둔다 paymentId={}",
				calling.getId(), ex);
			return;
		}

		LocalDateTime sentAt = LocalDateTime.now(clock);
		PgApproveResult result;
		try {
			result = paymentGatewayPort.approve(calling, windowAmount, PgCallSource.MEMBER_REQUEST);
			permit.complete(result.gatewayFault());
		} finally {
			permit.release();
		}

		reflect(calling, result, sentAt);
		recordCallResult(callLog, result);
	}

	private void reflect(Payment calling, PgApproveResult result, LocalDateTime sentAt) {
		switch (result.outcome()) {
			case APPROVED -> {
				PgApproval approval;
				try {
					approval = result.payment().toApproval();
				} catch (RuntimeException ex) {
					// 어댑터가 승인으로 나누지 않았어야 할 값이다. 그런 값으로 돈을 확정하지 않고 확인 중으로 둔다.
					log.error("승인 답을 옮기지 못해 확인 중으로 둔다 paymentId={}", calling.getId(), ex);
					return;
				}
				resolveLookupUseCase.apply(calling.getId(), PgLookupAnswer.approved(approval, null, false), sentAt);
			}
			case DECLINED -> afterCall("승인 거절 반영", calling,
				() -> paymentService.decline(calling.getId(), result.reason()));
			case UNDETERMINED -> {
				// 이 커밋에 실패해도 답을 받았으면 다시 확인은 그대로 한다. 시도는 확인 중이라 다시 확인한 답으로
				// 끝나고, 처음 답의 거절 사유는 버려진다.
				afterCall("결과 불명 반영", calling, () -> paymentService.markUnknown(
					calling.getId(), result.declinedWithoutReason(), result.reason()));
				if (result.answered()) {
					resolveLookupUseCase.resolve(
						calling.getId(), calling.getPgPaymentKey(), PgCallSource.MEMBER_REQUEST);
				}
			}
		}
	}

	/**
	 * 결제사를 부른 뒤의 반영. 같은 답으로 다시 판정하고, 바꿀지는 도메인이 정한다. 끝내 반영하지 못하면 시도를
	 * 확인 중으로 두고 지금 상태로 답한다.
	 */
	private void afterCall(String flow, Payment calling, Supplier<Boolean> reflection) {
		try {
			contentionRetry.run(flow, reflection, PaymentContention::isLoss, PaymentContention::exhausted);
		} catch (RuntimeException ex) {
			log.error("결제사 답을 반영하지 못해 확인 중으로 둔다 flow={} paymentId={}", flow, calling.getId(), ex);
		}
	}

	/** 기록이 판정과 응답을 흔들지 않는다. 판정의 정본은 이미 커밋됐고 이 행은 조사에서만 읽는다 */
	private void recordCallResult(PgCallLog callLog, PgApproveResult result) {
		try {
			pgCallLogService.recordResult(callLog, LocalDateTime.now(clock), result.callRecord());
		} catch (RuntimeException ex) {
			log.error("승인 호출 결과를 기록하지 못했다 pgCallLogId={}", callLog.getId(), ex);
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
