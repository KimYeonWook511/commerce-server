package com.commerce.payment.presentation.scheduler;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.commerce.payment.application.usecase.ExpirePaymentUseCase;
import com.commerce.payment.application.usecase.NotifyPaymentUseCase;
import com.commerce.payment.application.usecase.NotifyRefundUseCase;
import com.commerce.payment.application.usecase.ReconcilePaymentUseCase;

import lombok.RequiredArgsConstructor;

/**
 * 결제 후처리를 깨우는 진입점. 조회 조건이 달라 유스케이스는 갈리지만 진입점은 하나에 메서드를 나눠
 * 붙인다 — 주기를 따로 정해야 하면 메서드마다 붙이면 되고, 한 클래스에 모여 있어야 무엇이 언제 도는지
 * 한눈에 보인다.
 *
 * <p>여기 있는 주기 실행은 모두 결제 후처리 전용 풀에서 돈다. 이 도메인만 결제사를 부르므로, 공용 풀에
 * 두면 결제사가 느려질 때 주문 만료와 재고 복구까지 함께 멈춘다.
 *
 * <p>그 안에서 대사만 따로 떼어 대사 전용 풀에서 돈다. 대사는 한 주기에 대상을 다 처리해 밀린 만큼
 * 스레드를 오래 잡고, 같은 풀에 두면 그동안 통지가 스레드를 얻지 못한다.
 */
@Component
@Profile("!test")
@RequiredArgsConstructor
public class PaymentPostProcessScheduler {

	private final ReconcilePaymentUseCase reconcilePaymentUseCase;
	private final NotifyPaymentUseCase notifyPaymentUseCase;
	private final ExpirePaymentUseCase expirePaymentUseCase;
	private final NotifyRefundUseCase notifyRefundUseCase;

	@Scheduled(scheduler = PaymentSchedulerConfig.RECONCILE_SCHEDULER_BEAN,
		cron = "${payment.postprocess.reconcile.cron}")
	public void reconcile() {
		reconcilePaymentUseCase.reconcile();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.SCHEDULER_BEAN,
		cron = "${payment.postprocess.notify.cron}")
	public void notifyStalled() {
		notifyPaymentUseCase.notifyStalled();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.SCHEDULER_BEAN,
		cron = "${payment.postprocess.expire.cron}")
	public void expire() {
		expirePaymentUseCase.expire();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.SCHEDULER_BEAN,
		cron = "${payment.postprocess.refund.notify.cron}")
	public void notifyStalledRefunds() {
		notifyRefundUseCase.notifyStalled();
	}
}
