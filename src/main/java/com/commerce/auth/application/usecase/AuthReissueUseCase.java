package com.commerce.auth.application.usecase;

import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.RefreshTokenValidator;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.application.port.vo.RefreshTokenClaims;
import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.domain.Member;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원을 읽고 토큰을 모두 발급한 뒤에 로그인을 바꾼다. 그 앞의 실패는 로그인을 바꾸지 않아 같은 쿠키로 다시 재발급된다.
 * 보류와 끝냄은 같은 거부로 답하고, 바꾸는 명령은 실패해도 다시 부르지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthReissueUseCase {

	private final RefreshTokenValidator refreshTokenValidator;
	private final FindMemberService findMemberService;
	private final TokenIssuer tokenIssuer;
	private final LoginStore loginStore;

	/** @param arrivedAt 재발급 요청이 서버에 닿은 때 */
	public AuthLoginResult reissue(String refreshToken, Instant arrivedAt) {
		if (refreshToken == null) {
			throw rejected();
		}
		RefreshTokenClaims claims = refreshTokenValidator.validateRefreshToken(refreshToken);
		Member member = findMemberService.findById(claims.memberId()).orElseThrow(this::rejected);

		String newJti = UUID.randomUUID().toString();
		IssuedToken accessToken = tokenIssuer.createAccessToken(TokenClaims.of(member.getId(), member.getRole()));
		IssuedToken newRefreshToken = tokenIssuer.createRefreshToken(member.getId(), claims.sid(), newJti);

		LoginRotation rotation = loginStore.rotate(
			claims.sid(), claims.jti(), newJti, arrivedAt, newRefreshToken.expiresAt());
		return switch (rotation.outcome()) {
			case ROTATED -> AuthLoginResult.of(member, accessToken, newRefreshToken);
			case HELD -> throw rejected();
			case ENDED -> {
				// 응답으로는 다른 거부와 가를 수 없어, 이미 바뀐 refresh token이 와서 로그인을 끝냈다는 것은 이 로그로만 안다
				log.warn("재사용된 refresh token으로 로그인 끝냄 memberId={} sid={} elapsedMillis={}",
					member.getId(), claims.sid(), rotation.elapsedMillis() == null ? "" : rotation.elapsedMillis());
				throw rejected();
			}
		};
	}

	private AuthException rejected() {
		return new AuthException(AuthErrorCode.REFRESH_TOKEN_REJECTED);
	}
}
