package com.commerce.auth.application.port;

import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.TokenClaims;

public interface TokenIssuer {

	IssuedToken createAccessToken(TokenClaims claims);

	/** 역할은 싣지 않는다. 재발급이 회원을 다시 읽는다 */
	IssuedToken createRefreshToken(Long memberId, String sid, String jti);
}
