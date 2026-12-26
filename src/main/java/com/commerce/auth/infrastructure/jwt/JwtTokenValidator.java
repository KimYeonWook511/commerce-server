package com.commerce.auth.infrastructure.jwt;

import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import javax.crypto.SecretKey;

import org.slf4j.event.Level;
import org.springframework.stereotype.Component;

import com.commerce.auth.application.port.RefreshTokenValidator;
import com.commerce.auth.application.port.vo.RefreshTokenClaims;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.exception.SecurityErrorCode;
import com.commerce.common.security.exception.SecurityException;
import com.commerce.common.security.port.TokenValidator;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * access token은 인증 신원으로(common.security의 TokenValidator), refresh token은 로그인으로(RefreshTokenValidator)
 * 해석한다. 두 port가 JWT 파싱을 함께 쓰므로 한 adapter가 구현한다. 만료는 {@link Clock}으로 본다.
 *
 * <p>응답 코드로는 원인을 가를 수 없고 필터의 401은 예외 처리기에 닿지 않으며 로그아웃은 실패를 삼키므로,
 * 검증 실패마다 원인을 로그 하나로 여기서 남긴다. 만료는 정상으로 일어나므로 INFO, 나머지는 WARN이다. 토큰은 싣지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtTokenValidator implements TokenValidator, RefreshTokenValidator {

	private final JwtProperties jwtProperties;
	private final Clock clock;

	@Override
	public AuthenticationContext validate(String accessToken) {
		try {
			Claims claims = read(accessToken, jwtProperties.getAccessSecretKey(), JwtType.ACCESS_TOKEN, false);
			return new AuthenticationContext(memberId(claims), role(claims));
		} catch (InvalidTokenException e) {
			logFailure(JwtType.ACCESS_TOKEN, e.reason);
			throw new SecurityException(SecurityErrorCode.UNAUTHORIZED);
		}
	}

	@Override
	public RefreshTokenClaims validateRefreshToken(String refreshToken) {
		try {
			Claims claims = read(refreshToken, jwtProperties.getRefreshSecretKey(), JwtType.REFRESH_TOKEN, false);
			return new RefreshTokenClaims(memberId(claims), sid(claims), jti(claims));
		} catch (InvalidTokenException e) {
			logFailure(JwtType.REFRESH_TOKEN, e.reason);
			throw new AuthException(AuthErrorCode.REFRESH_TOKEN_REJECTED);
		}
	}

	@Override
	public Optional<String> readLoginIdIgnoringExpiry(String refreshToken) {
		try {
			Claims claims = read(refreshToken, jwtProperties.getRefreshSecretKey(), JwtType.REFRESH_TOKEN, true);
			return Optional.of(sid(claims));
		} catch (InvalidTokenException e) {
			logFailure(JwtType.REFRESH_TOKEN, e.reason);
			return Optional.empty();
		}
	}

	private Claims read(String token, SecretKey secretKey, JwtType expectedType, boolean ignoreExpiry) {
		Claims claims = parse(token, secretKey, ignoreExpiry);
		if (!expectedType.name().equals(claims.get("type"))) {
			throw new InvalidTokenException(Reason.TYPE);
		}
		return claims;
	}

	private Claims parse(String token, SecretKey secretKey, boolean ignoreExpiry) {
		if (token == null || token.isBlank()) {
			throw new InvalidTokenException(Reason.EMPTY);
		}
		Instant now = clock.instant();
		try {
			Claims claims = Jwts.parserBuilder()
				.setSigningKey(secretKey)
				.setClock(() -> Date.from(now))
				.build()
				.parseClaimsJws(token)
				.getBody();
			// jjwt는 exp와 같은 때를 아직 유효로 보지만, exp가 된 때부터 쓸 수 없어야 7일을 넘겨 쓰이지 않는다
			if (!ignoreExpiry && claims.getExpiration() != null && !now.isBefore(claims.getExpiration().toInstant())) {
				throw new InvalidTokenException(Reason.EXPIRED);
			}
			return claims;
		} catch (ExpiredJwtException e) {
			// 서명은 만료보다 먼저 확인되므로 여기 온 토큰은 서버가 서명한 것이다
			if (ignoreExpiry) {
				return e.getClaims();
			}
			throw new InvalidTokenException(Reason.EXPIRED);
		} catch (JwtException | IllegalArgumentException e) {
			throw new InvalidTokenException(Reason.SIGNATURE_OR_FORMAT);
		}
	}

	private Long memberId(Claims claims) {
		try {
			return Long.parseLong(claims.getSubject());
		} catch (NumberFormatException e) {
			throw new InvalidTokenException(Reason.MEMBER_ID);
		}
	}

	private Role role(Claims claims) {
		if (claims.get("role") instanceof String role) {
			try {
				return Role.valueOf(role);
			} catch (IllegalArgumentException e) {
				throw new InvalidTokenException(Reason.ROLE);
			}
		}
		throw new InvalidTokenException(Reason.ROLE);
	}

	private String sid(Claims claims) {
		return requiredText(claims.get("sid"), Reason.SID);
	}

	private String jti(Claims claims) {
		return requiredText(claims.get(Claims.ID), Reason.JTI);
	}

	private String requiredText(Object value, Reason reason) {
		if (value instanceof String text && !text.isBlank()) {
			return text;
		}
		throw new InvalidTokenException(reason);
	}

	private void logFailure(JwtType tokenType, Reason reason) {
		Level level = reason == Reason.EXPIRED ? Level.INFO : Level.WARN;
		log.atLevel(level).log("토큰 검증 실패 tokenType={} reason={}", tokenType, reason);
	}

	enum Reason {
		SIGNATURE_OR_FORMAT,
		EXPIRED,
		EMPTY,
		TYPE,
		MEMBER_ID,
		ROLE,
		SID,
		JTI
	}

	/** 원인을 로그로 남길 자리까지 나르는 내부 신호다. 밖으로 나가지 않는다 */
	private static final class InvalidTokenException extends RuntimeException {

		private final Reason reason;

		private InvalidTokenException(Reason reason) {
			super(null, null, false, false);
			this.reason = reason;
		}
	}
}
