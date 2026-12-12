package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 사람이 처리로 넘긴 환불 중 결제사에 취소를 보낸 적 있는 것을 결제 키로 조회해, 이 환불의 결제사 취소가 있으면
 * 완료한다. 새 취소는 보내지 않는다. 넘기기 직전에 보낸 취소가 넘긴 뒤 성립해도 완료가 되게 하려는 것이다. 주기
 * 실행으로만 돈다.
 *
 * <p>트랜잭션을 열지 않는다. 건마다 집기를 따로 커밋한 뒤 조회하고, 완료는 집기의 값과 대조한다. 다른 서버가 같은
 * 환불을 집었으면 물러난다. 그 차례의 나머지를 멈추는 것은 결제사 인증 실패뿐이다. 완료 알림은 환불 통지가 보낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RecheckReviewedRefundUseCase {

	private final RefundRepository refundRepository;
	private final PaymentRepository paymentRepository;
	private final RefundService refundService;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgAuthFailureAlert pgAuthFailureAlert;
	private final RefundPostProcessPolicy policy;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	public void recheck() {
		List<RefundTarget> targets = refundRepository.findRecheckTargets(
			policy.recheckBasedBefore(LocalDateTime.now(clock)));
		if (targets.isEmpty()) {
			return;
		}

		log.info("환불 넘긴 뒤 조회 시작 targets={}", targets.size());
		for (RefundTarget target : targets) {
			boolean authFailed;
			try {
				authFailed = recheckOne(target);
			} catch (Exception ex) {
				log.error("환불 넘긴 뒤 조회 실패 refundId={}", target.id(), ex);
				continue;
			}
			if (authFailed) {
				log.warn("결제사 인증 실패로 이번 차례의 나머지 환불을 조회하지 않는다 refundId={}", target.id());
				return;
			}
		}
	}

	/**
	 * 집고 조회한 뒤 이 환불의 결제사 취소가 있으면 완료한다.
	 *
	 * @return 조회가 인증 실패를 받았으면 true
	 */
	private boolean recheckOne(RefundTarget target) {
		Optional<Refund> picked = pick(target);
		if (picked.isEmpty()) {
			return false;
		}
		Refund refund = picked.get();
		RefundBasis basis = refund.basis();
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new IllegalStateException("환불의 결제가 없다 refundId=" + refund.getId()));

		PgRefundLookupResult result = paymentGatewayPort.findRefundCancel(
			payment.getPgPaymentKey(), refund.getRefundKey(), refund.getAmount(), PgCallSource.BATCH);
		if (result.authFailure()) {
			pgAuthFailureAlert.onAuthFailure(result.pgCode());
			return true;
		}
		if (result.lookup().outcome() != PgRefundLookup.Outcome.UNANSWERED || result.pgCode() != null) {
			// 결제사 본체가 답했다면 인증을 통과한 것이다.
			pgAuthFailureAlert.onAuthPassed();
		}
		applyRecheck(refund.getId(), basis, result.lookup());
		return false;
	}

	/**
	 * 조회 결과를 반영한다. 경합에 지면 새 트랜잭션으로 다시 하고, 끝내 반영하지 못하면 그대로 둬 다음 넘긴 뒤 조회
	 * 차례가 다시 집게 한다.
	 */
	private void applyRecheck(Long refundId, RefundBasis basis, PgRefundLookup lookup) {
		try {
			contentionRetry.run("환불 넘긴 뒤 조회 반영",
				() -> refundService.applyRecheck(refundId, basis, lookup),
				RecheckReviewedRefundUseCase::isLoss, lastLoss -> lastLoss);
		} catch (RuntimeException ex) {
			if (!isLoss(ex)) {
				throw ex;
			}
			log.info("경합에 다 져 넘긴 뒤 조회 결과를 반영하지 못하고 다음 차례에 맡긴다 refundId={}", refundId);
		}
	}

	/** 조회하기 전에 집어 따로 커밋한다. 다른 서버가 먼저 집었으면 부르지 않고 물러난다 */
	private Optional<Refund> pick(RefundTarget target) {
		try {
			Optional<Refund> picked = refundService.claimForRecheck(
				target.id(), target.basis(), LocalDateTime.now(clock));
			if (picked.isEmpty()) {
				log.info("환불을 집지 못해 이번 차례는 물러난다 refundId={}", target.id());
			}
			return picked;
		} catch (PaymentException ex) {
			if (ex.getErrorCode() != PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED) {
				throw ex;
			}
			log.info("다른 흐름과 겹쳐 이번 차례는 물러난다 refundId={}", target.id());
			return Optional.empty();
		}
	}

	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
	}
}
