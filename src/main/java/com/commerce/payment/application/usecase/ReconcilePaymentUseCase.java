package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.ApprovalResendPolicy;
import com.commerce.payment.domain.policy.PaymentPostProcessPolicy;
import com.commerce.payment.domain.policy.ReconcileWindow;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.ReconcileTarget;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 확인 중인 결제를 다시 확인할 대상을 고르고 집은 뒤 결제 키로 다시 확인해 정한다. 주기 실행으로만 돌고 밖에서
 * 부를 수 있는 경로가 없다. 다시 확인한 답이 승인 전이면 승인을 같은 멱등키로 다시 보낸다.
 *
 * <p>회수를 멈추지 않는다. 멈추면 결과를 모르는 결제가 활성 슬롯을 쥔 채 남아 그 주문을 영영 결제할 수
 * 없고, 그 건은 자동으로도 수동으로도 풀리지 않는다. 상한이 있는 것은 다시 집는 간격뿐이다.
 *
 * <p>트랜잭션을 열지 않는다. 건마다 단위작업이 따로 커밋되어 한 건이 실패해도 나머지가 돌고, 낙관 락
 * 충돌도 건별로 걸린다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReconcilePaymentUseCase {

	private static final String BACKLOG_SUBJECT = "결제 대사";

	/**
	 * 마지막으로 밀렸다고 알린 시각. 밀린 상태가 이어지는 동안 주기마다 알리면 통지 수단을 갈아끼우는
	 * 순간 같은 사실이 쏟아진다.
	 *
	 * <p>알린 사실을 행이 아니라 이 자리에 든다 — 밀림은 결제 하나가 아니라 그 주기 전체의 성질이라
	 * 남길 행이 없다. 그래서 인스턴스마다 따로 세고, 여럿이 돌면 그 수만큼 알림이 나간다. 통지 자체가
	 * 사람을 부르는 신호라 그 정도 중복은 감수한다.
	 */
	private volatile LocalDateTime lastBacklogAlertAt;

	private final PaymentRepository paymentRepository;
	private final PaymentService paymentService;
	private final NotificationPort notificationPort;
	private final PaymentPostProcessPolicy policy;
	private final ResolveLookupUseCase resolveLookupUseCase;
	private final SendApprovalUseCase sendApprovalUseCase;
	private final Clock clock;

	/**
	 * 집은 대상을 개수로 자르지 않고 다 처리한다. 자르면 남은 건이 다음 주기로 밀릴 뿐 총 처리 시간은
	 * 줄지 않고, 그 주기는 다음 시작 시각에야 오므로 잘게 쪼갤수록 마지막 건이 끝나는 시각이 뒤로 밀린다.
	 * 대신 대상이 임계를 넘으면 알린다 — 밀렸다는 사실이 조용히 잘려 사라지지 않게 한다.
	 */
	public void reconcile() {
		List<ReconcileTarget> targets = findTargets(LocalDateTime.now(clock));
		if (targets.isEmpty()) {
			return;
		}

		log.info("결제 대사 시작 targets={}", targets.size());
		alertIfBacklogged(targets.size(), LocalDateTime.now(clock));
		for (ReconcileTarget target : targets) {
			Optional<Payment> picked;
			try {
				picked = pick(target);
			} catch (Exception ex) {
				// 집기 자체가 깨진 자리다. 그 행을 읽어 온 적이 없어 남길 것이 식별자뿐이며, 집은 뒤의
				// 실패는 행을 손에 들고 더 자세히 남긴다.
				log.error("결제 대사가 집지 못했다 paymentId={}", target.id(), ex);
				continue;
			}
			picked.ifPresent(this::settle);
		}
	}

	/**
	 * 결제 키로 다시 확인해 그 답대로 정하고, 승인 전이면 승인을 다시 보낸다. 한 건이 깨져도 나머지는 돈다 —
	 * 확정하지 못한 건은 확인 중으로 남아 다음 회차가 다시 집는다.
	 */
	private void settle(Payment picked) {
		try {
			PgLookupAnswer answer =
				resolveLookupUseCase.resolve(picked.getId(), picked.getPgPaymentKey(), PgCallSource.BATCH);
			resendApproval(picked.getId(), answer);
		} catch (Exception ex) {
			// 집은 뒤라 행을 손에 들고 있다. 대사가 무더기로 깨질 때 무엇이 어느 상태에서 깨지는지는
			// 이 값들로만 갈리며, 없으면 건마다 다시 조회해야 한다.
			log.error("결제 대사 처리 실패 paymentId={} orderId={} status={}",
				picked.getId(), picked.getOrderId(), picked.getStatus(), ex);
		}
	}

	/**
	 * 정책이 허락하면 승인을 다시 보내고 그 답을 반영한다. 조회하는 사이 다른 흐름이 시도를 끝냈거나 다시 보내는
	 * 시간이 지났을 수 있어 시도와 시각을 조회 뒤에 읽는다.
	 *
	 * <p>서킷을 거치지 않는다. 보낸 뒤 그 자리에서 다시 조회하지 않고, 판단할 수 없는 답이면 다음 대사가 다시 확인한다.
	 */
	private void resendApproval(Long paymentId, PgLookupAnswer answer) {
		Payment attempt = paymentRepository.findById(paymentId)
			.orElseThrow(() -> new IllegalStateException("승인을 다시 보낼 시도가 없다 paymentId=" + paymentId));
		if (!ApprovalResendPolicy.allows(attempt, answer, LocalDateTime.now(clock))) {
			return;
		}

		log.info("승인 다시 보내기 paymentId={} orderId={} status={} approvalRequestedAt={}",
			paymentId, attempt.getOrderId(), attempt.getStatus(), attempt.getApprovalRequestedAt());
		sendApprovalUseCase.send(attempt, attempt.getAmount(), PgCallSource.BATCH)
			.ifPresent(sendApprovalUseCase::reflect);
	}

	/**
	 * 밀렸다는 것을 알린다. 한 번 알린 뒤에는 통지 간격이 지나야 다시 알린다 — 밀린 상태는 몇 주기를
	 * 이어가는데 그때마다 알리면 같은 사실이 쏟아진다. 그 간격은 미해결 건 통지가 쓰는 값과 같다.
	 *
	 * <p>알림이 실패해도 이 주기를 끝내지 않는다 — 전파하면 밀렸을 때 알리려고 둔 것이 밀렸을 때 회수를
	 * 통째로 멈추고, 대상이 그대로라 다음 주기도 같은 자리에서 죽는다. 실패한 알림의 시각은 남기지
	 * 않는다. 남기면 못 보낸 것이 보낸 것으로 세어져 다음 주기가 조용해진다.
	 */
	private void alertIfBacklogged(int targetCount, LocalDateTime now) {
		if (!policy.isReconcileBacklogged(targetCount) || isWithinAlertInterval(now)) {
			return;
		}
		try {
			notificationPort.notifyReconcileBacklog(
				BACKLOG_SUBJECT, targetCount, policy.reconcileBacklogThreshold());
			lastBacklogAlertAt = now;
		} catch (RuntimeException ex) {
			log.error("대사가 밀렸다는 알림을 보내지 못했다 targetCount={}", targetCount, ex);
		}
	}

	private boolean isWithinAlertInterval(LocalDateTime now) {
		return lastBacklogAlertAt != null && lastBacklogAlertAt.isAfter(policy.notifiedBefore(now));
	}

	/**
	 * 상태별로 나눠 고른다. 결과를 모르는 건에는 대사 유예가 없다 — 빨리 읽어 확정해야 한다. 회원 요청이
	 * 아직 같은 건을 다시 확인하는 중일 수 있으나, 겹쳐도 승인은 같은 결제 번호를 멱등 키로 나가고 답의
	 * 반영은 낙관 락이 하나씩 가른다. 승인을 부르고 응답을 기다리는 건만 부른 지 유예가 지났는지를 함께 본다.
	 *
	 * <p>회차별 임계 시각은 정책이 간격표에서 계산해 준다. 조회에는 상태·집은 횟수·임계 시각만 남아야
	 * 인덱스를 그대로 타고, 간격을 정하는 것도 인프라가 아니라 정책의 일이다.
	 */
	private List<ReconcileTarget> findTargets(LocalDateTime now) {
		LocalDateTime requestedBefore = policy.requestedBefore(now);

		List<ReconcileTarget> targets = new ArrayList<>();
		for (ReconcileWindow window : policy.reconcileWindows(now)) {
			targets.addAll(paymentRepository.findUnknownReconcileTargets(
				window.minReconcileCount(), window.maxReconcileCount(), window.reconciledBefore()));
			targets.addAll(paymentRepository.findInProgressReconcileTargets(
				requestedBefore, window.minReconcileCount(), window.maxReconcileCount(),
				window.reconciledBefore()));
		}
		return targets;
	}

	/**
	 * 집었다는 사실을 결제사를 부르기 전에 따로 커밋한다. 다른 주기가 같은 건을 이미 집었으면 두 가지로
	 * 갈린다 — 그 갱신이 이미 커밋됐으면 고를 때 본 회차와 달라져 빈 결과가 오고, 아직 커밋 전이면 낙관
	 * 락이 잡는다. 어느 쪽이든 부르지 않고 물러난다.
	 *
	 * @return 집은 결제. 물러났으면 비어 있다
	 */
	private Optional<Payment> pick(ReconcileTarget target) {
		try {
			Optional<Payment> picked =
				paymentService.recordReconciled(target.id(), target.reconcileCount(), LocalDateTime.now(clock));
			if (picked.isEmpty()) {
				log.info("다른 주기가 먼저 집어 이번 주기는 물러난다 paymentId={}", target.id());
			}
			return picked;
		} catch (PaymentException ex) {
			if (ex.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED) {
				log.info("다른 주기와 겹쳐 이번 주기는 물러난다 paymentId={}", target.id());
				return Optional.empty();
			}
			throw ex;
		}
	}
}
