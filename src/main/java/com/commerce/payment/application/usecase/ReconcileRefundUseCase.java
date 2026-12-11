package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.policy.ReconcileWindow;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결과를 모르는 환불과 보낸 지 유예가 지나도 답을 기다리는 환불을 결제 키로 먼저 조회해 정한다. 이 환불의 결제사
 * 취소가 있으면 다시 보내지 않고 완료하고, 없을 때만 판정이 정한 키로 다시 보낸다. 주기 실행으로만 돈다.
 *
 * <p>트랜잭션을 열지 않는다. 건마다 집기를 따로 커밋한 뒤 조회하고, 그 결과는 집기의 값과 대조해 반영한다. 다른
 * 서버가 같은 환불을 집었거나 조회 사이에 환불이 바뀌었으면 바꾸지 않고 물러난다. 그 차례의 나머지를 멈추는 것은
 * 결제사 인증 실패뿐이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReconcileRefundUseCase {

	private static final String BACKLOG_SUBJECT = "환불 대사";

	/** 마지막으로 밀렸다고 알린 시각. 발송 배치와 같은 까닭으로 인스턴스 안에 든다 */
	private volatile LocalDateTime lastBacklogAlertAt;

	private final RefundRepository refundRepository;
	private final PaymentRepository paymentRepository;
	private final RefundService refundService;
	private final PaymentGatewayPort paymentGatewayPort;
	private final SendRefundUseCase sendRefundUseCase;
	private final PgAuthFailureAlert pgAuthFailureAlert;
	private final NotificationPort notificationPort;
	private final RefundPostProcessPolicy policy;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/** 대상을 개수로 자르지 않고 다 처리하고, 밀렸다는 사실은 알림으로 드러낸다 */
	public void reconcile() {
		LocalDateTime now = LocalDateTime.now(clock);
		List<RefundTarget> targets = findTargets(now);
		if (targets.isEmpty()) {
			return;
		}

		log.info("환불 대사 시작 targets={}", targets.size());
		alertIfBacklogged(targets.size(), now);
		for (RefundTarget target : targets) {
			boolean authFailed;
			try {
				authFailed = reconcileOne(target);
			} catch (Exception ex) {
				log.error("환불 대사 처리 실패 refundId={} status={}", target.id(), target.status(), ex);
				continue;
			}
			if (authFailed) {
				log.warn("결제사 인증 실패로 이번 차례의 나머지 환불을 부르지 않는다 refundId={}", target.id());
				return;
			}
		}
	}

	/**
	 * 집고 조회한 뒤 판정대로 한다.
	 *
	 * @return 조회나 다시 보낸 취소가 인증 실패를 받았으면 true
	 */
	private boolean reconcileOne(RefundTarget target) {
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
			// 집기는 이미 커밋됐고 결과는 그대로 둔다. 고친 뒤 다음 차례가 다시 조회한다.
			pgAuthFailureAlert.onAuthFailure(result.pgCode());
			return true;
		}
		if (result.lookup().outcome() != PgRefundLookup.Outcome.UNANSWERED || result.pgCode() != null) {
			// 결제사 본체가 답했다면 인증을 통과한 것이다.
			pgAuthFailureAlert.onAuthPassed();
		}

		Optional<RefundSendKey> key = applyLookup(refund.getId(), basis, result.lookup());
		if (key.isEmpty()) {
			return false;
		}
		return sendRefundUseCase.send(refund.getId(), basis, key.get()) == SendOutcome.AUTH_FAILED;
	}

	/**
	 * 조회 결과를 반영한다. 경합에 지면 새 트랜잭션으로 다시 하고, 끝내 반영하지 못하면 그대로 둬 다음 차례가 다시
	 * 조회하게 한다. 보내기 멈춤은 반영하는 순간의 시각으로 본다.
	 *
	 * @return 다시 보내야 하면 그 키
	 */
	private Optional<RefundSendKey> applyLookup(Long refundId, RefundBasis basis, PgRefundLookup lookup) {
		try {
			return contentionRetry.run("환불 조회 반영",
				() -> refundService.applyLookup(refundId, basis, lookup, LocalDateTime.now(clock)),
				ReconcileRefundUseCase::isLoss, lastLoss -> lastLoss);
		} catch (RuntimeException ex) {
			if (isLoss(ex)) {
				log.info("경합에 다 져 환불 조회 결과를 반영하지 못하고 다음 차례에 맡긴다 refundId={}", refundId);
				return Optional.empty();
			}
			throw ex;
		}
	}

	/**
	 * 조회하기 전에 집어 따로 커밋한다. 다른 서버가 먼저 집었으면 고를 때 본 값이 달라 집지 않거나 낙관 락에 진다.
	 * 어느 쪽이든 부르지 않고 물러난다.
	 */
	private Optional<Refund> pick(RefundTarget target) {
		try {
			Optional<Refund> picked = refundService.claimForReconcile(
				target.id(), target.basis(), LocalDateTime.now(clock));
			if (picked.isEmpty()) {
				log.info("환불을 집지 못해 이번 차례는 물러난다 refundId={}", target.id());
			}
			return picked;
		} catch (PaymentException ex) {
			if (ex.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED) {
				log.info("다른 흐름과 겹쳐 이번 차례는 물러난다 refundId={}", target.id());
				return Optional.empty();
			}
			throw ex;
		}
	}

	/** 간격표가 된 결과를 모르는 환불과 보낸 지 유예가 지난 답을 기다리는 환불. 둘 다 열린 지 1시간이 안 된 것이다 */
	private List<RefundTarget> findTargets(LocalDateTime now) {
		LocalDateTime handOverBoundary = policy.handOverOpenedAtOrBefore(now);
		List<RefundTarget> targets = new ArrayList<>();
		for (ReconcileWindow window : policy.reconcileWindows(now)) {
			targets.addAll(refundRepository.findUnknownReconcileTargets(
				window.minReconcileCount(), window.maxReconcileCount(), window.reconciledBefore(), handOverBoundary));
		}
		targets.addAll(refundRepository.findInProgressReconcileTargets(
			policy.sendGraceRequestedBefore(now), handOverBoundary));
		return targets;
	}

	/**
	 * 밀렸다고 알린다. 알림이 실패해도 이 차례를 끝까지 돌고, 실패한 알림의 시각은 남기지 않아 다음 차례에 다시
	 * 알린다.
	 */
	private void alertIfBacklogged(int targetCount, LocalDateTime now) {
		if (!policy.isBacklogged(targetCount) || !policy.shouldAlertBacklog(lastBacklogAlertAt, now)) {
			return;
		}
		try {
			notificationPort.notifyReconcileBacklog(BACKLOG_SUBJECT, targetCount, policy.backlogThreshold());
			lastBacklogAlertAt = now;
		} catch (RuntimeException ex) {
			log.error("환불 대사가 밀렸다는 알림을 보내지 못했다 targetCount={}", targetCount, ex);
		}
	}

	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
	}
}
