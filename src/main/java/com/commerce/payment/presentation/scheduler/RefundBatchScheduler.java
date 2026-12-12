package com.commerce.payment.presentation.scheduler;

import java.util.concurrent.TimeUnit;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.RecheckReviewedRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;

import lombok.RequiredArgsConstructor;

/**
 * 환불 배치를 깨우는 진입점. 네 배치 모두 앞 차례가 끝난 뒤 쉬고 다시 돌아, 한 차례가 길어져도 같은 배치가 겹쳐 돌지
 * 않는다.
 *
 * <p>결제사를 부르는 셋은 환불 풀에서, 1시간 넘기기는 자기 스레드에서 돈다. 1시간 넘기기는 차례 사이의 쉼만큼 늦게
 * 넘길 수 있어, 늦어도 열린 때부터 1시간과 한 주기 안에 넘긴다.
 */
@Component
@Profile("!test")
@RequiredArgsConstructor
public class RefundBatchScheduler {

	/** 앞 차례가 끝난 뒤 다음 차례까지 쉬는 초 */
	static final long DELAY_SECONDS = 10;

	private final DispatchRefundUseCase dispatchRefundUseCase;
	private final ReconcileRefundUseCase reconcileRefundUseCase;
	private final RecheckReviewedRefundUseCase recheckReviewedRefundUseCase;
	private final HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

	@Scheduled(scheduler = PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		fixedDelay = DELAY_SECONDS, timeUnit = TimeUnit.SECONDS)
	public void dispatch() {
		dispatchRefundUseCase.dispatch();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		fixedDelay = DELAY_SECONDS, timeUnit = TimeUnit.SECONDS)
	public void reconcile() {
		reconcileRefundUseCase.reconcile();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		fixedDelay = DELAY_SECONDS, timeUnit = TimeUnit.SECONDS)
	public void recheck() {
		recheckReviewedRefundUseCase.recheck();
	}

	@Scheduled(scheduler = PaymentSchedulerConfig.REFUND_HAND_OVER_SCHEDULER_BEAN,
		fixedDelay = DELAY_SECONDS, timeUnit = TimeUnit.SECONDS)
	public void handOver() {
		handOverOverdueRefundUseCase.handOver();
	}
}
