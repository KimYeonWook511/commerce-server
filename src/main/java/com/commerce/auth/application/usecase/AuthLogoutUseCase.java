package com.commerce.auth.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.RefreshTokenValidator;

import lombok.RequiredArgsConstructor;

/**
 * 쿠키의 refresh token이 가리키는 로그인을 끝낸다. 만료됐거나 재발급으로 바뀐 refresh token이어도 서버가 서명한 것이면 끝낸다.
 * 읽을 수 있는 로그인이 없으면 끝낼 것이 없어 그대로 성공이다.
 */
@Component
@RequiredArgsConstructor
public class AuthLogoutUseCase {

	private final RefreshTokenValidator refreshTokenValidator;
	private final LoginStore loginStore;

	public void logout(String refreshToken) {
		if (refreshToken == null) {
			return;
		}
		refreshTokenValidator.readLoginIdIgnoringExpiry(refreshToken).ifPresent(loginStore::end);
	}
}
