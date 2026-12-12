package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 아직 결제사로 보내지 않은 환불을 보낸다. 회원 요청 흐름이 보내지 못한 환불과 받아들이지 않은 결제 시도의 환불이
 * 여기서 나간다. 주기 실행으로만 돈다.
 *
 * <p>트랜잭션을 열지 않는다. 건마다 집기와 반영이 따로 커밋되어 한 건이 실패해도 나머지가 돈다. 그 차례의
 * 나머지를 멈추는 것은 결제사 인증 실패뿐이다 — 인증은 상점 전체에 걸려 나머지도 같은 답을 받는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DispatchRefundUseCase {

	private static final String BACKLOG_SUBJECT = "환불 발송";

	/**
	 * 마지막으로 밀렸다고 알린 시각. 밀림은 그 차례 전체의 성질이라 남길 행이 없어 인스턴스 안에 든다. 서버마다
	 * 따로 알려도 통지 자체가 사람을 부르는 신호라 그 정도 중복은 감수한다.
	 */
	private volatile LocalDateTime lastBacklogAlertAt;

	private final RefundRepository refundRepository;
	private final SendRefundUseCase sendRefundUseCase;
	private final NotificationPort notificationPort;
	private final RefundPostProcessPolicy policy;
	private final Clock clock;

	/**
	 * 대상을 개수로 자르지 않고 다 보낸다. 1시간 약속은 따로 도는 1시간 넘기기와 집는 순간의 보내기 멈춤 확인이
	 * 지키고, 밀렸다는 사실은 알림으로 드러낸다.
	 */
	public void dispatch() {
		LocalDateTime now = LocalDateTime.now(clock);
		List<RefundTarget> targets = refundRepository.findDispatchTargets(
			policy.dispatchOpenedBefore(now), policy.sendStopOpenedAtOrBefore(now));
		if (targets.isEmpty()) {
			return;
		}

		log.info("환불 발송 시작 targets={}", targets.size());
		alertIfBacklogged(targets.size(), now);
		for (RefundTarget target : targets) {
			SendOutcome outcome;
			try {
				outcome = sendRefundUseCase.send(target.id(), target.basis(), RefundSendKey.SAME);
			} catch (Exception ex) {
				log.error("환불 발송 실패 refundId={}", target.id(), ex);
				continue;
			}
			if (outcome == SendOutcome.AUTH_FAILED) {
				log.warn("결제사 인증 실패로 이번 차례의 나머지 환불을 보내지 않는다 refundId={}", target.id());
				return;
			}
		}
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
			log.error("환불 발송이 밀렸다는 알림을 보내지 못했다 targetCount={}", targetCount, ex);
		}
	}
}
