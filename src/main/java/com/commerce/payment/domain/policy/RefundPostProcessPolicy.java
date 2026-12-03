package com.commerce.payment.domain.policy;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 환불을 언제 운영자에게 알리는지 정하는 정책. 시각만 받아 판정하고 아무것도 실행하지 않는다.
 *
 * <p>컨테이너 등록 애노테이션을 두지 않는 이유는 결제 정책과 같다. 아래 값들이 운영 설정에서 오는데
 * 애노테이션을 붙이면 설정을 읽는 일까지 도메인이 하게 된다.
 */
public class RefundPostProcessPolicy {

	/** 접수된 지 이만큼 지나도록 돈이 돌아가지 않으면 운영자에게 알린다 */
	private final Duration notifyEscalation;

	/** 알린 뒤 다시 알리기까지의 간격 */
	private final Duration notifyInterval;

	public RefundPostProcessPolicy(Duration notifyEscalation, Duration notifyInterval) {
		this.notifyEscalation = notifyEscalation;
		this.notifyInterval = notifyInterval;
	}

	/** 접수된 지 통지 승급 시간이 지난 건을 가르는 임계 시각 */
	public LocalDateTime createdBeforeForNotify(LocalDateTime at) {
		return at.minus(notifyEscalation);
	}

	/** 다시 알릴 때가 된 건을 가르는 임계 시각. 아직 알린 적이 없으면 그것만으로 대상이다 */
	public LocalDateTime notifiedBefore(LocalDateTime at) {
		return at.minus(notifyInterval);
	}
}
