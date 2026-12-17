package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.dto.RefundRetryResult;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RetryClaim;
import com.commerce.payment.domain.RetrySendPreparation;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundRecheckPolicy;
import com.commerce.payment.domain.policy.RefundRetryDecision;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 운영자가 운영자 환불 대상 하나를 골라 운영자 환불한다. 결제사에 먼저 조회해 이 환불의 결제사 취소가 있으면 보내지 않고
 * 완료하고, 없음을 확인했고 그 결제에 서버가 보내지 않은 취소가 없을 때만 한 번 보낸다.
 *
 * <p>트랜잭션을 열지 않는다. 집기와 보내기 직전 확인을 각각 따로 커밋한 뒤 결제사를 부르고, 답은 그 확인의 근거와 대조해
 * 새 트랜잭션으로 반영한다. 완료되지 않았어도 오류가 아니라 환불의 지금 상태로 답한다. 결제사 호출은 운영자 요청 출처로
 * 하고 승인 서킷을 거치지 않는다 — 운영자는 결제사가 돌아왔는지 확인하려고 누른다.
 *
 * <p>전이가 알린 시각 기록처럼 운영자 환불이 아닌 쓰기와의 낙관 락 경합에 지면 그 전이를 새 트랜잭션으로 다시 한다. 끝내
 * 지면 바꾸지 않고 자기 집기를 놓은 뒤 지금 상태로 답한다. 반영하지 못한 결제사 취소는 다음 운영자 환불의 조회가 완료로
 * 잡는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetryRefundUseCase {

	private final RefundService refundService;
	private final PgCallLogService pgCallLogService;
	private final RefundRepository refundRepository;
	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgAuthFailureAlert pgAuthFailureAlert;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/**
	 * @throws PaymentException 환불이 없으면 {@link PaymentErrorCode#REFUND_NOT_FOUND}, 아직 서버가 진행하는 환불이면
	 *                          {@link PaymentErrorCode#REFUND_NOT_RETRYABLE}
	 */
	public RefundRetryResult retry(Long refundId) {
		// 아직 자기 집기가 없어 그대로 다시 집는다. 다시 집을 때의 BUSY는 다른 운영자 환불의 집기다.
		Optional<RetryClaim> claimed = contended(refundId, "운영자 환불 집기",
			() -> refundService.claimRetry(refundId, LocalDateTime.now(clock)));
		if (claimed.isEmpty()) {
			return current(refundId);
		}
		RetryClaim claim = claimed.get();
		switch (claim.outcome()) {
			case NOT_RETRYABLE -> throw new PaymentException(PaymentErrorCode.REFUND_NOT_RETRYABLE);
			case ALREADY_SUCCEEDED, BUSY -> {
				log.info("운영자 환불이 결제사를 부르지 않고 지금 상태를 돌려준다 refundId={} claim={}",
					refundId, claim.outcome());
				return current(refundId);
			}
			case CLAIMED -> retryClaimed(refundId, claim.basis());
		}
		RefundRetryResult result = current(refundId);
		log.info("운영자 환불 끝 refundId={} refundStatus={} reviewReason={}",
			refundId, result.refundStatus(), result.reviewReason());
		return result;
	}

	/** 조회한 뒤 판정대로 완료하거나, 보내지 않고 끝내거나, 보낸다 */
	private void retryClaimed(Long refundId, RefundBasis basis) {
		Refund refund = refundRepository.findById(refundId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new IllegalStateException("환불의 결제가 없다 refundId=" + refundId));

		PgRefundLookupResult result = paymentGatewayPort.findRefundCancel(
			payment.getPgPaymentKey(), refund.getRefundKey(), refund.getAmount(), PgCallSource.ADMIN_REQUEST);
		alertLookupAuth(result);
		PgRefundLookup lookup = result.lookup();
		RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryLookup(lookup);
		if (decision.errorLog()) {
			log.error("운영자 환불 조회의 이 환불 표시 취소가 이 환불의 취소와 맞지 않는다 refundId={} outcome={}",
				refundId, lookup.outcome());
		}
		switch (decision.action()) {
			case SUCCEED -> settleOrRelease(refundId, basis, "운영자 환불 조회 반영",
				() -> refundService.confirmRetry(refundId, basis, decision.cancels()));
			case SETTLE -> settleOrRelease(refundId, basis, "운영자 환불 조회 반영",
				() -> refundService.settleRetryWithoutSend(refundId, basis, decision.reviewCode()));
			case SEND -> send(refund, payment, basis, lookup.balanceAmount());
		}
	}

	/**
	 * 보내기 직전 확인을 커밋한 뒤 보낸다. 조회가 읽은 잔액을 잔액 확인 값으로 실어, 조회한 뒤 그 결제에 다른 취소가 생겼으면
	 * 결제사가 취소하지 않게 한다.
	 */
	private void send(Refund refund, Payment payment, RefundBasis claimBasis, Long balanceAmount) {
		Long refundId = refund.getId();
		// 알린 시각은 근거에 없어, 다시 할 때 근거가 그대로면 이어 가고 다른 운영자 환불이 집었으면 물러난다.
		Optional<RetrySendPreparation> prepared = contended(refundId, "운영자 환불 보내기 직전 확인",
			() -> refundService.prepareRetrySend(refundId, claimBasis, LocalDateTime.now(clock)));
		if (prepared.isEmpty()) {
			release(refundId, claimBasis);
			return;
		}
		RetrySendPreparation preparation = prepared.get();
		if (preparation.outcome() != RetrySendPreparation.Outcome.PREPARED) {
			// 보낸 뒤 유예 전이면 그 까닭이 이미 남았고, 근거가 달라졌으면 다른 운영자 환불이 1분 뒤 집은 것이다.
			log.info("운영자 환불이 결제사에 보내지 않는다 refundId={} outcome={}", refundId, preparation.outcome());
			return;
		}
		RefundBasis basis = preparation.basis();

		PgCallLog callLog;
		try {
			callLog = pgCallLogService.startRefundCall(
				payment.getId(), refundId, preparation.pgIdempotencyKey(), LocalDateTime.now(clock));
		} catch (RuntimeException ex) {
			// 기록 없이 부르면 답을 못 받았을 때 요청이 갔는지 되짚을 근거가 없다. 집기를 놓아 다음 운영자 환불이 바로 집게 한다.
			log.error("운영자 환불 호출 기록을 남기지 못해 결제사를 부르지 않는다 refundId={}", refundId, ex);
			release(refundId, basis);
			return;
		}

		PgCancelRequest request = new PgCancelRequest(payment.getPgPaymentKey(), refund.getRefundKey(),
			preparation.pgIdempotencyKey(), refund.getReason(), refund.getAmount(), balanceAmount);
		PgCancelResult result = paymentGatewayPort.cancel(request, PgCallSource.ADMIN_REQUEST);
		try {
			reflect(refundId, basis, result);
		} finally {
			recordCallResult(callLog, result);
			alertCancelAuth(result);
		}
	}

	/** 답을 보내기 직전 확인의 근거와 대조해 반영한다. 근거가 달라졌으면 그 환불은 다른 운영자 환불이 맡았다 */
	private void reflect(Long refundId, RefundBasis basis, PgCancelResult result) {
		RefundRetryDecision decision = RefundRecheckPolicy.decideOnRetryAnswer(result.answer());
		Optional<Boolean> applied = contended(refundId, "운영자 환불 답 반영",
			() -> decision.action() == RefundRetryDecision.Action.SUCCEED
				? refundService.confirmRetry(refundId, basis, decision.cancels())
				: refundService.settleRetryAnswer(refundId, basis, result.answer(), result.pgCode(), result.pgMessage()));
		if (applied.isEmpty()) {
			release(refundId, basis);
		}
		boolean changed = applied.orElse(false);
		if (decision.errorLog()) {
			log.error("운영자 환불 결제사 취소 답이 이 환불의 취소와 맞지 않는다 refundId={} outcome={} pgCode={} applied={}",
				refundId, result.answer().outcome(), result.pgCode(), changed);
		}
		if (!changed) {
			log.info("운영자 환불 결제사 답을 반영하지 않는다 refundId={} outcome={}", refundId, result.answer().outcome());
		}
	}

	/** 반영이 경합에 끝내 지면 바꾸지 않고 자기 집기를 놓는다 */
	private void settleOrRelease(Long refundId, RefundBasis basis, String flow, Supplier<Boolean> transition) {
		if (contended(refundId, flow, transition).isEmpty()) {
			release(refundId, basis);
		}
	}

	/** 놓기까지 경합에 끝내 지면 운영자 환불 시작 시각이 남아도 1분 뒤에는 다음 운영자 환불이 집는다 */
	private void release(Long refundId, RefundBasis basis) {
		contended(refundId, "운영자 환불 놓기", () -> refundService.releaseRetry(refundId, basis));
	}

	/**
	 * 전이를 경합에 지면 새로 읽은 행으로 다시 한다.
	 *
	 * @return 끝내 지면 비어 있다
	 */
	private <T> Optional<T> contended(Long refundId, String flow, Supplier<T> transition) {
		try {
			return Optional.of(contentionRetry.run(flow, transition, RetryRefundUseCase::isLoss, lastLoss -> lastLoss));
		} catch (RuntimeException ex) {
			if (isLoss(ex)) {
				log.info("경합에 다 져 바꾸지 않는다 refundId={} flow={}", refundId, flow);
				return Optional.empty();
			}
			throw ex;
		}
	}

	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
	}

	/** 기록이 반영을 흔들지 않는다. 반영의 정본은 이미 커밋됐고 이 행은 조사에서만 읽는다 */
	private void recordCallResult(PgCallLog callLog, PgCancelResult result) {
		try {
			pgCallLogService.recordResult(callLog, LocalDateTime.now(clock), result.callRecord());
		} catch (RuntimeException ex) {
			log.error("운영자 환불 호출 결과를 기록하지 못했다 pgCallLogId={}", callLog.getId(), ex);
		}
	}

	/** 결제사 본체가 답한 조회면 인증을 통과한 것이다 */
	private void alertLookupAuth(PgRefundLookupResult result) {
		if (result.authFailure()) {
			pgAuthFailureAlert.onAuthFailure(result.pgCode());
		} else if (result.lookup().outcome() != PgRefundLookup.Outcome.UNANSWERED || result.pgCode() != null) {
			pgAuthFailureAlert.onAuthPassed();
		}
	}

	/**
	 * 정상 답이나 결제사 오류 코드가 실린 답은 결제사 본체가 인증을 확인한 뒤의 답이다. 답을 못 받았거나 앞단이 코드 없이
	 * 막은 답으로는 인증을 통과했는지 알 수 없어 이어짐을 끝내지 않는다.
	 */
	private void alertCancelAuth(PgCancelResult result) {
		if (result.authFailure()) {
			pgAuthFailureAlert.onAuthFailure(result.pgCode());
		} else if (result.callRecord().errorType() == PgErrorType.NONE || result.pgCode() != null) {
			pgAuthFailureAlert.onAuthPassed();
		}
	}

	private RefundRetryResult current(Long refundId) {
		return RefundRetryResult.from(refundRepository.findById(refundId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND)));
	}
}
