package com.commerce.auth.application.port.vo;

/**
 * 재발급 판정 결과. {@code elapsedMillis}는 바로 직전 refresh token으로 끝냈을 때 그 토큰이 바뀐 뒤 닿기까지
 * 지난 밀리초이고, 그 밖에는 null이다.
 */
public record LoginRotation(Outcome outcome, Long elapsedMillis) {

	public enum Outcome {
		ROTATED,
		HELD,
		ENDED
	}

	public static LoginRotation rotated() {
		return new LoginRotation(Outcome.ROTATED, null);
	}

	public static LoginRotation held() {
		return new LoginRotation(Outcome.HELD, null);
	}

	public static LoginRotation ended(Long elapsedMillis) {
		return new LoginRotation(Outcome.ENDED, elapsedMillis);
	}
}
