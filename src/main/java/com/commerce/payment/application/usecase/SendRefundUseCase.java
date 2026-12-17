package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 환불 하나를 집어 결제사 취소로 보내고 그 답을 반영한다. 회원 취소와 환불 배치가 함께 쓴다.
 *
 * <p>트랜잭션을 열지 않는다. 집기를 따로 커밋한 뒤 결제사를 부르고 답을 새 트랜잭션으로 반영한다. 집기에 지면
 * 이긴 흐름이 부르고 있거나 이미 정한 것이라 부르지 않고 물러난다. 같은 키로 보낼지 새 키로 보낼지는 부르는
 * 쪽이 정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SendRefundUseCase {

	private final RefundService refundService;
	private final PgCallLogService pgCallLogService;
	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgCallGuard pgCallGuard;
	private final PgAuthFailureAlert pgAuthFailureAlert;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	public enum SendOutcome {
		/** 고를 때 본 값이 바뀌었거나 보내기 멈춤이 지나 집지 않았다 */
		NOT_CLAIMED,
		/** 결제사를 부르지 않았다. 서킷이 막았거나 집은 뒤 호출 기록을 남기지 못했다 */
		NOT_CALLED,
		/** 결제사를 불러 답을 받았다 */
		CALLED,
		/** 결제사가 인증 실패로 답했다 */
		AUTH_FAILED
	}

	/**
	 * 회원 취소 흐름에서 접수한 환불을 바로 보낸다. 결제사 장애 때 요청 스레드를 지키려고 승인 서킷의 허락을 받고,
	 * 허락이 없으면 보내지 않은 채로 두어 발송 배치가 맡게 한다.
	 *
	 * @param observed 접수할 때 커밋한 환불의 근거 값
	 */
	public SendOutcome sendNow(Long refundId, RefundBasis observed) {
		Optional<PgCallPermit> permit = pgCallGuard.tryAcquire();
		if (permit.isEmpty()) {
			log.info("결제사 서킷이 막아 환불을 보내지 않고 둔다 refundId={}", refundId);
			return SendOutcome.NOT_CALLED;
		}
		try {
			return send(refundId, observed, RefundSendKey.SAME, PgCallSource.MEMBER_REQUEST, permit.get());
		} finally {
			// 부르지 않고 끝났거나 예외로 끝나도 허락을 돌려준다. 남으면 반열림 서킷의 시험 호출 결과가 다 모이지 않는다.
			permit.get().release();
		}
	}

	/**
	 * 배치가 환불을 보낸다. 배치는 서킷을 거치지 않는다.
	 *
	 * @param observed 대상을 고르거나 앞서 집을 때 본 근거 값
	 */
	public SendOutcome send(Long refundId, RefundBasis observed, RefundSendKey key) {
		return send(refundId, observed, key, PgCallSource.BATCH, null);
	}

	private SendOutcome send(
		Long refundId,
		RefundBasis observed,
		RefundSendKey key,
		PgCallSource source,
		PgCallPermit permit
	) {
		Optional<Refund> claimed = claim(refundId, observed, key);
		if (claimed.isEmpty()) {
			return SendOutcome.NOT_CLAIMED;
		}
		Refund refund = claimed.get();
		RefundBasis basis = refund.basis();
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new IllegalStateException("환불의 결제가 없다 refundId=" + refundId));
		PgCancelRequest request = new PgCancelRequest(payment.getPgPaymentKey(), refund.getRefundKey(),
			refund.getPgIdempotencyKey(), refund.getReason(), refund.getAmount(), null);

		PgCallLog callLog;
		try {
			callLog = pgCallLogService.startRefundCall(
				payment.getId(), refundId, refund.getPgIdempotencyKey(), LocalDateTime.now(clock));
		} catch (RuntimeException ex) {
			// 기록 없이 부르면 답을 못 받았을 때 요청이 갔는지 되짚을 근거가 없다. 집은 환불은 대사가 조회로 정한다.
			log.error("환불 호출 기록을 남기지 못해 결제사를 부르지 않고 대사에 맡긴다 refundId={}", refundId, ex);
			return SendOutcome.NOT_CALLED;
		}

		PgCancelResult result = paymentGatewayPort.cancel(request, source);
		if (permit != null) {
			permit.complete(result.gatewayFault());
		}
		reflect(refundId, basis, result);
		recordCallResult(callLog, result);
		alertAuth(result);
		return result.authFailure() ? SendOutcome.AUTH_FAILED : SendOutcome.CALLED;
	}

	/** 집기에 지면 다른 흐름이 같은 환불을 집은 것이라 물러난다 */
	private Optional<Refund> claim(Long refundId, RefundBasis observed, RefundSendKey key) {
		try {
			Optional<Refund> claimed = refundService.claimForSend(refundId, observed, key, LocalDateTime.now(clock));
			if (claimed.isEmpty()) {
				log.info("환불을 집지 못해 보내지 않는다 refundId={}", refundId);
			}
			return claimed;
		} catch (PaymentException ex) {
			if (ex.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED) {
				log.info("다른 흐름이 먼저 집어 이 환불을 보내지 않는다 refundId={}", refundId);
				return Optional.empty();
			}
			throw ex;
		}
	}

	/**
	 * 답을 반영한다. 경합에 지면 새 트랜잭션으로 다시 하고, 끝내 반영하지 못하면 보낸 상태로 남겨 대사가 조회로
	 * 정하게 한다. 결제사 답을 받은 뒤라 여기서 예외를 올리면 부른 쪽이 결과를 잘못 읽는다.
	 */
	private void reflect(Long refundId, RefundBasis basis, PgCancelResult result) {
		try {
			contentionRetry.run("환불 답 반영",
				() -> refundService.applyCancelAnswer(
					refundId, basis, result.answer(), result.pgCode(), result.pgMessage()),
				SendRefundUseCase::isLoss, lastLoss -> lastLoss);
		} catch (RuntimeException ex) {
			if (isLoss(ex)) {
				log.info("경합에 다 져 환불 답을 반영하지 못하고 대사에 맡긴다 refundId={}", refundId);
				return;
			}
			log.error("환불 답을 반영하지 못해 대사에 맡긴다 refundId={}", refundId, ex);
		}
	}

	/** 기록이 반영을 흔들지 않는다. 반영의 정본은 이미 커밋됐고 이 행은 조사에서만 읽는다 */
	private void recordCallResult(PgCallLog callLog, PgCancelResult result) {
		try {
			pgCallLogService.recordResult(callLog, LocalDateTime.now(clock), result.callRecord());
		} catch (RuntimeException ex) {
			log.error("환불 호출 결과를 기록하지 못했다 pgCallLogId={}", callLog.getId(), ex);
		}
	}

	/**
	 * 정상 답이나 결제사 오류 코드가 실린 답은 결제사 본체가 인증을 확인한 뒤의 답이다. 답을 못 받았거나 앞단이
	 * 코드 없이 막은 답으로는 인증을 통과했는지 알 수 없어 이어짐을 끝내지 않는다.
	 */
	private void alertAuth(PgCancelResult result) {
		if (result.authFailure()) {
			pgAuthFailureAlert.onAuthFailure(result.pgCode());
		} else if (result.callRecord().errorType() == PgErrorType.NONE || result.pgCode() != null) {
			pgAuthFailureAlert.onAuthPassed();
		}
	}

	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
	}
}
