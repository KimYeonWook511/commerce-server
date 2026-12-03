package com.commerce.order.domain;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 주문을 결제할 수 있는 기한. 주문의 만료 시점은 이 정책만 계산한다.
 *
 * <p>기한이 운영 설정에서 오므로 등록 애노테이션을 두지 않고, 등록하는 자리가 값을 읽어 넘긴다.
 */
public class OrderPaymentDeadline {

	private final Duration paymentWindow;

	public OrderPaymentDeadline(Duration paymentWindow) {
		this.paymentWindow = paymentWindow;
	}

	/** 이 시각부터 주문은 결제할 수 없다 */
	public LocalDateTime expiresAt(LocalDateTime createdAt) {
		return createdAt.plus(paymentWindow);
	}

	/** {@code now}에 이미 만료된 주문의 생성 시각 상한. 이 시각에 만든 주문도 만료다 */
	public LocalDateTime latestExpiredCreatedAt(LocalDateTime now) {
		return now.minus(paymentWindow);
	}
}
