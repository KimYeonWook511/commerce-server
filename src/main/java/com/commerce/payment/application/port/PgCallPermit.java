package com.commerce.payment.application.port;

/**
 * {@link PgCallGuard}가 내준 허락. 흐름이 어떤 경로로 끝나든 {@link #complete}나 {@link #release} 중
 * 하나로 한 번 끝내야 한다. 끝내지 않은 허락이 있으면 시험 호출 결과가 다 모이지 않아 거절이 풀리지 않는다.
 * 처음 부른 것만 반영하고 그 뒤 호출은 무시한다.
 */
public interface PgCallPermit {

	/**
	 * 결제사 어댑터의 결과 값을 받았을 때 그 결과를 알린다.
	 *
	 * @param gatewayFault 결제사가 제대로 답하지 못했나. true만 실패로 센다
	 */
	void complete(boolean gatewayFault);

	/** 결과 값을 받지 못하고 끝났을 때 허락을 돌려준다. 판정에 넣지 않는다 */
	void release();
}
