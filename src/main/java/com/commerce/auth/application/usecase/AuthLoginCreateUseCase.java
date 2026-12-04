package com.commerce.auth.application.usecase;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.member.domain.Member;

import lombok.RequiredArgsConstructor;

/** 가입과 로그인이 함께 쓰는 로그인 만들기 */
@Component
@RequiredArgsConstructor
public class AuthLoginCreateUseCase {

	private final TokenIssuer tokenIssuer;
	private final LoginStore loginStore;

	/** 토큰을 모두 발급한 뒤 저장소에 로그인을 만든다. 발급이 실패하면 저장소에 남는 것이 없다 */
	public AuthLoginResult create(Member member) {
		String sid = UUID.randomUUID().toString();
		String jti = UUID.randomUUID().toString();

		IssuedToken accessToken = tokenIssuer.createAccessToken(TokenClaims.of(member.getId(), member.getRole()));
		IssuedToken refreshToken = tokenIssuer.createRefreshToken(member.getId(), sid, jti);

		loginStore.create(sid, jti, refreshToken.expiresAt());

		return AuthLoginResult.of(member, accessToken, refreshToken);
	}
}
