package com.commerce.auth.application.dto;

import java.time.Duration;

import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.member.domain.Member;

import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;

/** 가입·로그인으로 만든 로그인. refresh token은 그 유효 시간 동안 남는 쿠키로만 내보낸다 */
@Getter
public class AuthLoginResult {

	private AuthMemberResult member;
	private String accessToken;
	private long expiresIn;
	private String refreshToken;
	private Duration refreshTokenValidity;

	@Builder(access = AccessLevel.PRIVATE)
	private AuthLoginResult(AuthMemberResult member, String accessToken, long expiresIn, String refreshToken,
		Duration refreshTokenValidity) {
		this.member = member;
		this.accessToken = accessToken;
		this.expiresIn = expiresIn;
		this.refreshToken = refreshToken;
		this.refreshTokenValidity = refreshTokenValidity;
	}

	public static AuthLoginResult of(Member member, IssuedToken accessToken, IssuedToken refreshToken) {
		return AuthLoginResult.builder()
			.member(AuthMemberResult.from(member))
			.accessToken(accessToken.value())
			.expiresIn(accessToken.validity().toSeconds())
			.refreshToken(refreshToken.value())
			.refreshTokenValidity(refreshToken.validity())
			.build();
	}

}
