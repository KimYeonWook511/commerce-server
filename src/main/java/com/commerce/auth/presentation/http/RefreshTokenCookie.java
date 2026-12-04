package com.commerce.auth.presentation.http;

import java.time.Duration;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * refresh token 쿠키. 스크립트가 읽지 못하고 HTTPS와 같은 사이트의 요청에만, {@code /auth} 아래 요청에만 실린다.
 * 유지 기간은 refresh token의 유효 시간이다.
 */
@Component
public class RefreshTokenCookie {

	static final String NAME = "refreshToken";
	private static final String PATH = "/auth";

	public ResponseCookie issue(String refreshToken, Duration validity) {
		return build(refreshToken, validity);
	}

	/** 같은 속성의 빈 값으로 브라우저의 쿠키를 지운다 */
	public ResponseCookie expire() {
		return build("", Duration.ZERO);
	}

	private ResponseCookie build(String value, Duration maxAge) {
		return ResponseCookie.from(NAME, value)
			.httpOnly(true)
			.secure(true)
			.sameSite("Strict")
			.path(PATH)
			.maxAge(maxAge)
			.build();
	}
}
