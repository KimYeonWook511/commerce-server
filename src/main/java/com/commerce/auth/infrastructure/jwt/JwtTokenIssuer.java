package com.commerce.auth.infrastructure.jwt;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.TokenClaims;

import io.jsonwebtoken.Jwts;
import lombok.RequiredArgsConstructor;

/** {@code exp}는 초 단위라 발급한 때부터 유효 시간을 더한 뒤 초 아래를 버린다. 그래서 설정한 시간을 넘겨 쓰이지 않는다 */
@Component
@RequiredArgsConstructor
public class JwtTokenIssuer implements TokenIssuer {

	private final JwtProperties jwtProperties;
	private final Clock clock;

	@Override
	public IssuedToken createAccessToken(TokenClaims claims) {
		Instant now = clock.instant();
		Duration validity = Duration.ofMillis(jwtProperties.getAccessExpiration());
		Instant expiresAt = expiresAt(now, validity);

		String token = Jwts.builder()
			.setSubject(claims.memberId().toString())
			.claim("role", claims.memberRole())
			.claim("type", JwtType.ACCESS_TOKEN)
			.setIssuedAt(Date.from(now))
			.setExpiration(Date.from(expiresAt))
			.signWith(jwtProperties.getAccessSecretKey())
			.compact();
		return new IssuedToken(token, expiresAt, validity);
	}

	@Override
	public IssuedToken createRefreshToken(Long memberId, String sid, String jti) {
		Instant now = clock.instant();
		Duration validity = Duration.ofMillis(jwtProperties.getRefreshExpiration());
		Instant expiresAt = expiresAt(now, validity);

		String token = Jwts.builder()
			.setSubject(memberId.toString())
			.claim("sid", sid)
			.setId(jti)
			.claim("type", JwtType.REFRESH_TOKEN)
			.setExpiration(Date.from(expiresAt))
			.signWith(jwtProperties.getRefreshSecretKey())
			.compact();
		return new IssuedToken(token, expiresAt, validity);
	}

	private Instant expiresAt(Instant now, Duration validity) {
		return now.plus(validity).truncatedTo(ChronoUnit.SECONDS);
	}
}
