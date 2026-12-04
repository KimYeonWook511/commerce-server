package com.commerce.auth.application.port;

import java.util.Optional;

import com.commerce.auth.application.port.vo.RefreshTokenClaims;

/** refresh token을 검증하는 port. 검증에 실패한 원인은 구현이 로그로 남기고, 부르는 쪽은 다시 남기지 않는다 */
public interface RefreshTokenValidator {

	/** 서명·type·만료·회원 번호·로그인 번호·토큰 번호를 확인한다. 어기면 {@code AuthException(REFRESH_TOKEN_REJECTED)} */
	RefreshTokenClaims validateRefreshToken(String refreshToken);

	/** 로그아웃용. 만료를 보지 않고 서명과 type만 확인해 로그인 번호를 읽는다. 읽지 못하면 빈 값이다 */
	Optional<String> readLoginIdIgnoringExpiry(String refreshToken);
}
