package com.commerce.payment.application.port;

import java.util.Optional;

/**
 * 회원 요청 흐름이 결제사를 부르기 직전에 "지금 불러도 되나"를 묻는 자리. 결제사 실패가 이어지면 한동안
 * 부르지 않고 바로 거절해, 응답 없는 결제사를 기다리며 요청 스레드를 쥐는 호출이 더 생기지 않게 한다.
 */
public interface PgCallGuard {

	/** 불러도 되면 허락을, 거절이면 빈 값을 돌려준다 */
	Optional<PgCallPermit> tryAcquire();
}
