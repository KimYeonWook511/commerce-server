package com.commerce.payment.presentation.scheduler;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;

/**
 * 결제 후처리가 쓰는 전용 스레드 풀. 이 도메인의 배치만 이 풀에서 돈다.
 *
 * <p>공용 풀을 키우는 것으로도 당장은 되지만 그 크기가 결제 배치 수에 묶인다. 배치를 하나 더 붙일
 * 때마다 공용 풀을 함께 올려야 하고, 안 올리면 조용히 다시 밀린다. 그 연결은 코드 어디에도 드러나지
 * 않는다. 풀을 나누면 결제 쪽 숫자를 바꿔도 다른 도메인이 영향을 받지 않는다.
 *
 * <p>이 풀이 생기면 스프링이 공용 풀을 더 이상 만들지 않는다. 그것을 {@code common.scheduling}이
 * 직접 만들어 두므로, 그 자리가 사라지면 다른 도메인의 배치가 이 풀로 흘러들어 격리가 무너진다.
 *
 * <p>진입점과 같은 자리에 둔다. 이 풀은 도메인 정책이 아니라 그 진입 방식에 딸린 실행 설정이라,
 * 도메인 정책을 등록하는 자리에 섞으면 그 자리의 뜻이 흐려진다.
 *
 * <p>그 안에서 대사를 다시 나눈다. 대사는 한 주기에 대상을 다 처리하므로 밀린 만큼 스레드를 오래 잡는데,
 * 같은 풀에 두면 그동안 통지가 스레드를 얻지 못해 운영자가 쌓인 환불과 결제를 모른다. 주기 실행은 자기
 * 자신이 겹치지는 않지만 그것이 다른 진입점의 굶주림까지 막아 주지는 않는다.
 */
@Configuration
public class PaymentSchedulerConfig {

	/**
	 * 진입점이 이 이름으로 풀을 가리킨다. 양쪽에 문자열을 따로 적지 않는 것은, 이름이 어긋나면 그 빈을
	 * 찾지 못해 애플리케이션이 기동에서 멈추기 때문이다. 조용히 공용 풀로 되돌아가는 것은 이름이 틀렸을
	 * 때가 아니라 풀 지정을 아예 빠뜨렸을 때다.
	 */
	public static final String SCHEDULER_BEAN = "paymentPostProcessTaskScheduler";

	/** 대사 진입점이 가리키는 풀. 오래 잡는 쪽을 여기 몰아 나머지 후처리가 굶지 않게 한다 */
	public static final String RECONCILE_SCHEDULER_BEAN = "paymentReconcileTaskScheduler";

	/**
	 * 결제사를 부르는 환불 배치(발송·대사·넘긴 뒤 조회)의 풀. 결제사가 느리면 이 배치들이 스레드를 오래 잡으므로
	 * 통지 풀과 결제 대사 풀에서 떼어 낸다.
	 */
	public static final String REFUND_SCHEDULER_BEAN = "refundTaskScheduler";

	/**
	 * 1시간 넘기기만 도는 스레드. 결제사가 답하지 않아 환불 풀이 모두 잡혀도 1시간 약속을 지키도록 그 풀과도 뗀다.
	 */
	public static final String REFUND_HAND_OVER_SCHEDULER_BEAN = "refundHandOverScheduler";

	/**
	 * 환불 풀의 크기. 배치가 결제사에 동시에 낼 수 있는 호출 수가 여기에 걸린다 — 결제 대사 풀과 합쳐 결제사에 동시에
	 * 나가는 배치 호출은 많아야 결제 대사 1, 환불 2다.
	 */
	static final int REFUND_POOL_SIZE = 2;

	@Bean(SCHEDULER_BEAN)
	public TaskScheduler paymentPostProcessTaskScheduler(
		ThreadPoolTaskSchedulerBuilder builder,
		@Value("${payment.postprocess.scheduler.pool-size}") int poolSize
	) {
		// 밀릴 때 어느 도메인이 스레드를 쥐고 있는지 로그로 가른다.
		return builder.poolSize(poolSize).threadNamePrefix("payment-postprocess-").build();
	}

	@Bean(RECONCILE_SCHEDULER_BEAN)
	public TaskScheduler paymentReconcileTaskScheduler(
		ThreadPoolTaskSchedulerBuilder builder,
		@Value("${payment.postprocess.scheduler.reconcile-pool-size}") int poolSize
	) {
		return builder.poolSize(poolSize).threadNamePrefix("payment-reconcile-").build();
	}

	@Bean(REFUND_SCHEDULER_BEAN)
	public TaskScheduler refundTaskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
		return builder.poolSize(REFUND_POOL_SIZE).threadNamePrefix("refund-batch-").build();
	}

	@Bean(REFUND_HAND_OVER_SCHEDULER_BEAN)
	public TaskScheduler refundHandOverScheduler(ThreadPoolTaskSchedulerBuilder builder) {
		return builder.poolSize(1).threadNamePrefix("refund-hand-over-").build();
	}
}
