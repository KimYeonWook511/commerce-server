package com.commerce.order.application.port;

import java.time.Duration;

/**
 * 밖에서 온 주문 생성 멱등키를 선점해 같은 요청이 동시에 두 번 들어오는 것을 막는다. DB 유일 제약은
 * 안전망으로 남고, 정상 흐름의 방어는 이 층이 한다. 생성 시점에는 주문이 아직 없어 회원으로 묶는다.
 */
public interface OrderIdempotencyStore {

	boolean reserve(Long memberId, String idempotencyKey, Duration ttl);

	void clear(Long memberId, String idempotencyKey);
}
