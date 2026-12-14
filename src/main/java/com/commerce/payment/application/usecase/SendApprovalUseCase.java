package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.support.PaymentContention;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgLookupAnswer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 확인 중인 시도의 승인을 결제사에 보내고 그 답을 반영한다. 보내는 일과 반영하는 일을 나눈 것은 회원 요청이 그
 * 사이에 서킷에 결과를 알리기 때문이다. 서킷의 허락을 받는 일과 판단할 수 없는 답 뒤의 다시 확인은 부르는 쪽이 한다.
 *
 * <p>트랜잭션을 열지 않는다. 결제사는 트랜잭션 밖에서 부르고 답은 각자의 트랜잭션에서 낙관 락으로 커밋한다. 경합에
 * 지면 시도를 다시 읽어 같은 답으로 다시 판정하고, 끝내 반영하지 못하면 확인 중으로 둔다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SendApprovalUseCase {

	private final PaymentGatewayPort paymentGatewayPort;
	private final PaymentService paymentService;
	private final PgCallLogService pgCallLogService;
	private final ResolveLookupUseCase resolveLookupUseCase;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/**
	 * 호출 기록을 남기고 결제사를 부른다. 호출 기록을 남기지 못하면 부르지 않는다 — 기록 없이 부르면 응답을 못
	 * 받았을 때 요청이 갔는지 되짚을 근거가 없다. 그때 시도는 확인 중으로 남아 대사가 결제 키로 조회해 끝낸다.
	 *
	 * @return 보낸 승인과 그 답. 부르지 않았으면 비어 있다
	 */
	public Optional<Sent> send(Payment attempt, int amount, PgCallSource source) {
		PgCallLog callLog;
		try {
			callLog = pgCallLogService.startApproveCall(
				attempt.getId(), attempt.getPaymentNumber(), LocalDateTime.now(clock));
		} catch (RuntimeException ex) {
			log.error("승인 호출 기록을 남기지 못해 결제사를 부르지 않고 확인 중으로 둔다 paymentId={}",
				attempt.getId(), ex);
			return Optional.empty();
		}

		LocalDateTime sentAt = LocalDateTime.now(clock);
		PgApproveResult result = paymentGatewayPort.approve(attempt, amount, source);
		return Optional.of(new Sent(attempt.getId(), callLog, result, sentAt));
	}

	/** 받은 답을 시도에 반영하고 호출 결과를 기록한다 */
	public void reflect(Sent sent) {
		Long paymentId = sent.paymentId();
		PgApproveResult result = sent.result();
		switch (result.outcome()) {
			case APPROVED -> confirm(sent);
			case DECLINED -> commit("승인 거절 반영", paymentId,
				() -> paymentService.decline(paymentId, result.reason()));
			case UNDETERMINED -> commit("결과 불명 반영", paymentId,
				() -> paymentService.markUnknown(paymentId, result.declinedWithoutReason(), result.reason()));
		}
		recordCallResult(sent.callLog(), result);
	}

	private void confirm(Sent sent) {
		PgApproval approval;
		try {
			approval = sent.result().payment().toApproval();
		} catch (RuntimeException ex) {
			// 어댑터가 승인으로 나누지 않았어야 할 값이다. 그런 값으로 돈을 확정하지 않고 확인 중으로 둔다.
			log.error("승인 답을 옮기지 못해 확인 중으로 둔다 paymentId={}", sent.paymentId(), ex);
			return;
		}
		resolveLookupUseCase.apply(sent.paymentId(), PgLookupAnswer.approved(approval, null, false), sent.sentAt());
	}

	private void commit(String flow, Long paymentId, Supplier<Boolean> reflection) {
		try {
			contentionRetry.run(flow, reflection, PaymentContention::isLoss, PaymentContention::exhausted);
		} catch (RuntimeException ex) {
			log.error("결제사 답을 반영하지 못해 확인 중으로 둔다 flow={} paymentId={}", flow, paymentId, ex);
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
	 * 보낸 승인과 그 답.
	 *
	 * @param sentAt 결제사를 부르기 직전에 읽은 시각
	 */
	public record Sent(Long paymentId, PgCallLog callLog, PgApproveResult result, LocalDateTime sentAt) {
	}
}
