package com.commerce.payment.application.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundConfirmation;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.RetryClaim;
import com.commerce.payment.domain.RetrySendPreparation;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.policy.RefundRecheckDecision;
import com.commerce.payment.domain.policy.RefundRecheckPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 접수된 환불 하나를 고치는 트랜잭션 단위작업. 결제사 취소로 완료할 때만 결제 행의 돌려준 금액을 함께 고치고,
 * 그 밖에는 환불만 로드해 결제 버전을 올리지 않는다.
 *
 * <p>낙관 락 충돌은 잡지 않고 던진다. 물러날지 다시 할지는 트랜잭션 밖의 흐름이 정한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

	private final RefundRepository refundRepository;
	private final PaymentRepository paymentRepository;
	private final RefundPostProcessPolicy refundPostProcessPolicy;

	/** 통지를 보낸 뒤에 남긴다. 먼저 남기면 전송이 실패했을 때 알린 것으로 남아 다시 알리지 않는다 */
	@Transactional
	public void recordNotified(Long id, LocalDateTime notifiedAt) {
		Refund refund = load(id);
		refund.recordNotified(notifiedAt);
		refundRepository.saveChecked(refund);
	}

	/**
	 * 결제사로 보내기 직전에 집어 커밋한다. 고를 때 본 값이 그대로이고 보내기 멈춤 전일 때만 집는다.
	 *
	 * @param observed 고를 때 본 근거 값
	 * @return 집었으면 집은 환불. 뒤의 답 반영은 그 {@link Refund#basis()}로 대조한다
	 */
	@Transactional
	public Optional<Refund> claimForSend(Long id, RefundBasis observed, RefundSendKey key, LocalDateTime now) {
		Refund refund = load(id);
		if (refund.claimForSend(observed, key, now, refundPostProcessPolicy).isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(refundRepository.saveChecked(refund));
	}

	/**
	 * 보낸 취소에 결제사가 한 답을 반영한다. 다음 행동은 판정이 정하고, 그 답을 받은 집기의 근거가 지금 행과
	 * 같을 때만 바꾼다.
	 *
	 * @param basis  그 취소를 보내기 전에 집기가 남긴 근거 값
	 * @param pgCode    결제사 코드. 운영자 환불 대상으로 넘길 때 기록하며 분기에 쓰지 않는다
	 * @param pgMessage 결제사 오류 응답의 문구. 넘길 때 환불이 환불 거절 사유로 남길지 정한다
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean applyCancelAnswer(
		Long id,
		RefundBasis basis,
		PgCancelAnswer answer,
		String pgCode,
		String pgMessage
	) {
		Refund refund = load(id);
		RefundRecheckDecision decision = RefundRecheckPolicy.decideOnAnswer(refund.getStatus(), answer);
		boolean changed = switch (decision.action()) {
			case SUCCEED -> confirm(refund, decision.cancels(), basis, RefundStatus.IN_PROGRESS);
			case MANUAL_REVIEW -> refund.reviewByAnswer(basis, decision.reviewCode(), pgCode, pgMessage);
			case HOLD -> refund.markUnknown(basis, decision.pendingAnswer());
			case LEAVE, RESEND_SAME_KEY, RESEND_NEW_KEY -> false;
		};
		if (decision.errorLog()) {
			log.error("결제사 취소 답이 이 환불의 취소와 맞지 않는다 refundId={} outcome={} pgCode={} applied={}",
				id, answer.outcome(), pgCode, changed);
		}
		if (!changed) {
			return false;
		}
		if (decision.action() != RefundRecheckDecision.Action.SUCCEED) {
			refundRepository.saveChecked(refund);
			log.info("환불 결제사 답 반영 refundId={} status={} reviewCode={} pendingAnswer={}",
				id, refund.getStatus(), refund.getReviewCode(), refund.getPendingAnswer());
		}
		return true;
	}

	/**
	 * 환불 대사가 조회하기 전에 집어 커밋한다. 고를 때 본 값이 그대로일 때만 집는다.
	 *
	 * @param observed 고를 때 본 근거 값
	 * @return 집었으면 집은 환불. 조회 뒤의 전이는 그 {@link Refund#basis()}로 대조한다
	 */
	@Transactional
	public Optional<Refund> claimForReconcile(Long id, RefundBasis observed, LocalDateTime now) {
		Refund refund = load(id);
		if (refund.claimForReconcile(observed, now, refundPostProcessPolicy).isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(refundRepository.saveChecked(refund));
	}

	/**
	 * 환불 대사가 결제 키로 조회한 결과를 반영한다. 다음 행동은 판정이 정하고, 그 조회 앞의 집기 근거가 지금 행과
	 * 같을 때만 바꾼다. 다시 보내는 일은 하지 않고 쓸 키만 돌려준다.
	 *
	 * @param basis 조회하기 전에 집기가 남긴 근거 값
	 * @param now   보내기 멈춤을 볼 지금 시각
	 * @return 다시 보내야 하면 그 키
	 */
	@Transactional
	public Optional<RefundSendKey> applyLookup(Long id, RefundBasis basis, PgRefundLookup lookup, LocalDateTime now) {
		Refund refund = load(id);
		RefundRecheckDecision decision = RefundRecheckPolicy.decideOnLookup(refund.getStatus(),
			refund.getPendingAnswer(), refund.getAmount(), lookup,
			refundPostProcessPolicy.isSendStopped(refund.getCreatedAt(), now));
		boolean changed = switch (decision.action()) {
			case SUCCEED -> confirm(refund, decision.cancels(), basis, RefundStatus.UNKNOWN);
			case MANUAL_REVIEW -> refund.reviewByLookup(basis, decision.reviewCode());
			case HOLD -> refund.holdAnswerMismatch(basis);
			case LEAVE, RESEND_SAME_KEY, RESEND_NEW_KEY -> false;
		};
		if (decision.errorLog()) {
			log.error("결제사 조회의 이 환불 표시 취소가 이 환불의 취소와 맞지 않는다 refundId={} outcome={} applied={}",
				id, lookup.outcome(), changed);
		}
		if (changed && decision.action() != RefundRecheckDecision.Action.SUCCEED) {
			refundRepository.saveChecked(refund);
			log.info("환불 조회 결과 반영 refundId={} status={} reviewCode={} pendingAnswer={}",
				id, refund.getStatus(), refund.getReviewCode(), refund.getPendingAnswer());
		}
		return decision.sendKey();
	}

	/**
	 * 열린 지 1시간이 된 환불을 결제사를 부르지 않고 사람이 처리로 넘긴다. 고를 때 본 값이 그대로이고 지금 시각으로도
	 * 1시간이 됐을 때만 바꾼다.
	 *
	 * @param observed 고를 때 본 근거 값
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean handOver(Long id, RefundBasis observed, LocalDateTime now) {
		Refund refund = load(id);
		if (!refund.handOver(observed, now, refundPostProcessPolicy)) {
			return false;
		}
		refundRepository.saveChecked(refund);
		log.info("환불 사람이 처리로 넘김 refundId={} reviewCode={}", id, refund.getReviewCode());
		return true;
	}

	/**
	 * 완료 알림을 보내는 데 성공한 뒤 남긴다. 먼저 남기면 전송이 실패했을 때 다시 보내지 않는다.
	 */
	@Transactional
	public void recordCompletionNotified(Long id, LocalDateTime notifiedAt) {
		Refund refund = load(id);
		if (refund.recordCompletionNotified(notifiedAt)) {
			refundRepository.saveChecked(refund);
		}
	}

	/**
	 * 운영자 환불이 환불을 집어 커밋한다. 집었을 때만 저장한다.
	 *
	 * @throws PaymentException 환불이 없으면 {@link PaymentErrorCode#REFUND_NOT_FOUND}
	 */
	@Transactional
	public RetryClaim claimRetry(Long id, LocalDateTime now) {
		Refund refund = refundRepository.findById(id)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
		RetryClaim claim = refund.claimRetry(now, refundPostProcessPolicy);
		if (claim.outcome() == RetryClaim.Outcome.CLAIMED) {
			refundRepository.saveChecked(refund);
		}
		return claim;
	}

	/**
	 * 운영자 환불이 조회나 취소 답에서 확인한 이 환불의 결제사 취소로 완료한다. 집기나 보내기 직전 확인의 근거가 지금
	 * 행과 같을 때만 바꾼다.
	 *
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean confirmRetry(Long id, RefundBasis basis, List<PgRefundCancel> cancels) {
		return confirm(load(id), cancels, basis, RefundStatus.MANUAL_REVIEW);
	}

	/**
	 * 운영자 환불이 결제사에 보내지 않고 끝난 까닭을 남긴다. 집기의 근거가 지금 행과 같을 때만 바꾼다.
	 *
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean settleRetryWithoutSend(Long id, RefundBasis basis, RefundReviewCode reviewCode) {
		Refund refund = load(id);
		if (!refund.settleRetryWithoutSend(basis, reviewCode)) {
			return false;
		}
		refundRepository.saveChecked(refund);
		log.info("운영자 환불이 보내지 않고 끝남 refundId={} reviewCode={}", id, reviewCode);
		return true;
	}

	/**
	 * 운영자 환불이 결제사에 보내기 직전에 집기가 그대로인지 확인하고 커밋한다. 새 키를 써야 하는데 보낸 뒤 유예가 지나지
	 * 않았으면 보내지 않고 그 까닭을 같은 트랜잭션에서 남긴다.
	 *
	 * @param basis 집기가 돌려준 근거 값
	 */
	@Transactional
	public RetrySendPreparation prepareRetrySend(Long id, RefundBasis basis, LocalDateTime now) {
		Refund refund = load(id);
		RetrySendPreparation preparation = refund.prepareRetrySend(basis, now, refundPostProcessPolicy);
		if (preparation.outcome() == RetrySendPreparation.Outcome.PREPARED) {
			refundRepository.saveChecked(refund);
		} else if (preparation.outcome() == RetrySendPreparation.Outcome.RESEND_TOO_SOON) {
			refund.settleRetryWithoutSend(basis, RefundReviewCode.RESEND_TOO_SOON);
			refundRepository.saveChecked(refund);
			log.info("운영자 환불이 보낸 뒤 유예가 지나지 않아 보내지 않음 refundId={}", id);
		}
		return preparation;
	}

	/**
	 * 운영자 환불이 보낸 취소에 결제사가 한 완료되지 않은 답을 반영한다. 보내기 직전 확인의 근거가 지금 행과 같을 때만
	 * 바꾼다.
	 *
	 * @param basis     보내기 직전 확인이 돌려준 근거 값
	 * @param pgCode    결제사 코드. 기록하며 분기에 쓰지 않는다
	 * @param pgMessage 결제사 오류 응답의 문구. 결제사 거절이면 환불 거절 사유로 남는다
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean settleRetryAnswer(
		Long id,
		RefundBasis basis,
		PgCancelAnswer answer,
		String pgCode,
		String pgMessage
	) {
		Refund refund = load(id);
		if (!refund.settleRetryAnswer(basis, answer, pgCode, pgMessage)) {
			return false;
		}
		refundRepository.saveChecked(refund);
		log.info("운영자 환불 결제사 답 반영 refundId={} reviewCode={} pendingAnswer={}",
			id, refund.getReviewCode(), refund.getPendingAnswer());
		return true;
	}

	/**
	 * 운영자 환불이 결제사를 부르지 못하고 끝나 집기를 놓는다. 근거가 지금 행과 같을 때만 바꾼다.
	 *
	 * @return 바꿨으면 true
	 */
	@Transactional
	public boolean releaseRetry(Long id, RefundBasis basis) {
		Refund refund = load(id);
		if (!refund.releaseRetry(basis)) {
			return false;
		}
		refundRepository.saveChecked(refund);
		return true;
	}

	/**
	 * 결제사 취소로 완료하고 결제 행의 돌려준 금액을 함께 올린다. 결제가 완료와 금액을 한 번에 다뤄 따로 놀지 않는다.
	 * 금액 기록이 어긋났거나 결제사에서 두 번 취소됐으면 도메인이 돌려준 값을 보고 에러 로그를 남긴다.
	 */
	private boolean confirm(Refund refund, List<PgRefundCancel> cancels, RefundBasis basis, RefundStatus expected) {
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new IllegalStateException("환불의 결제가 없다 refundId=" + refund.getId()));
		RefundConfirmation confirmation = payment.confirmRefundByPg(refund, cancels, basis, expected);
		if (!confirmation.isConfirmed()) {
			if (confirmation.outcome() != RefundConfirmation.Outcome.STALE) {
				// 어댑터가 이 환불의 취소로 가른 항목을 결제가 받지 않았다. 가르는 코드의 결함이다.
				log.error("결제사 취소로 환불을 완료하지 못했다 refundId={} outcome={}",
					refund.getId(), confirmation.outcome());
			}
			return false;
		}
		paymentRepository.saveChecked(payment);
		refundRepository.saveChecked(refund);
		if (confirmation.outcome() == RefundConfirmation.Outcome.CONFIRMED_AMOUNT_NOT_RECORDED) {
			log.error("돌려준 금액이 환불 금액 합을 넘게 돼 결제 행에 올리지 않았다 refundId={} paymentId={} amount={}",
				refund.getId(), payment.getId(), refund.getAmount());
		}
		if (confirmation.duplicateCancel()) {
			log.error("결제사에서 한 환불이 두 번 취소됐다 refundId={} transactionKeys={}", refund.getId(),
				cancels.stream().map(PgRefundCancel::transactionKey).collect(Collectors.joining(",")));
		}
		log.info("환불 완료 refundId={} paymentId={} amount={}", refund.getId(), payment.getId(), refund.getAmount());
		return true;
	}

	/**
	 * 단위작업은 내부 식별자로 다시 로드한다. 밖에서 온 값으로 한 건을 집는 조회는 소유 확인이 새지
	 * 않았는지 대조하는 기준이라 그 개수를 늘리지 않는다.
	 */
	private Refund load(Long id) {
		return refundRepository.findById(id)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}
}
