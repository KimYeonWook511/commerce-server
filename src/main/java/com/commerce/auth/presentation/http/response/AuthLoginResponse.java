package com.commerce.auth.presentation.http.response;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.dto.AuthMemberResult;

/** refresh token은 본문에 싣지 않고 쿠키로만 준다 */
public record AuthLoginResponse(String accessToken, long expiresIn, AuthMemberResult member) {

	public static AuthLoginResponse from(AuthLoginResult result) {
		return new AuthLoginResponse(result.getAccessToken(), result.getExpiresIn(), result.getMember());
	}
}
