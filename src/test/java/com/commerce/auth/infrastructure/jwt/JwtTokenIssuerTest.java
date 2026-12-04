package com.commerce.auth.infrastructure.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import javax.crypto.SecretKey;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.member.domain.MemberRole;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;

class JwtTokenIssuerTest {

	/** 초 아래가 있는 시각이어야 exp가 초 아래를 버리는지 보인다 */
	private static final Instant NOW = Instant.parse("2026-12-04T00:00:00.750Z");

	private final JwtProperties jwtProperties = jwtProperties();
	private final JwtTokenIssuer jwtTokenIssuer = new JwtTokenIssuer(jwtProperties, Clock.fixed(NOW, ZoneOffset.UTC));

	@DisplayName("access token은 exp - iat가 설정한 30분이고 유효 시간도 그 값이다")
	@Test
	void createAccessToken_whenIssued_expiresAfterConfiguredValidity() {
		// when
		IssuedToken issued = jwtTokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER));

		// then
		Claims claims = parse(issued.value(), jwtProperties.getAccessSecretKey());
		long seconds = (claims.getExpiration().getTime() - claims.getIssuedAt().getTime()) / 1000;
		assertThat(seconds).isEqualTo(1800L);
		assertThat(issued.validity()).isEqualTo(Duration.ofMinutes(30));
		assertThat(issued.expiresAt()).isEqualTo(claims.getExpiration().toInstant());
		assertThat(claims.getSubject()).isEqualTo("1");
		assertThat(claims.get("role", String.class)).isEqualTo("ROLE_USER");
		assertThat(claims.get("type", String.class)).isEqualTo("ACCESS_TOKEN");
	}

	@DisplayName("refresh token은 회원 번호·로그인 번호·토큰 번호·타입을 싣고 역할은 싣지 않으며 발급 시각부터 7일에서 초 아래를 버린 때 만료된다")
	@Test
	void createRefreshToken_whenIssued_carriesLoginIdsAndExpiresInSevenDays() {
		// when
		IssuedToken issued = jwtTokenIssuer.createRefreshToken(1L, "sid-1", "jti-1");

		// then
		Claims claims = parse(issued.value(), jwtProperties.getRefreshSecretKey());
		Instant expected = Instant.parse("2026-12-11T00:00:00Z");
		assertThat(claims.getSubject()).isEqualTo("1");
		assertThat(claims.get("sid", String.class)).isEqualTo("sid-1");
		assertThat(claims.getId()).isEqualTo("jti-1");
		assertThat(claims.get("type", String.class)).isEqualTo("REFRESH_TOKEN");
		assertThat(claims).doesNotContainKey("role");
		assertThat(claims.getExpiration().toInstant()).isEqualTo(expected);
		assertThat(issued.expiresAt()).isEqualTo(expected);
		assertThat(issued.validity()).isEqualTo(Duration.ofDays(7));
	}

	private Claims parse(String token, SecretKey key) {
		// 고정 시계의 토큰을 지금 시각으로 검증하면 만료로 보일 수 있어 그 시각으로 읽는다
		return Jwts.parserBuilder()
			.setSigningKey(key)
			.setClock(() -> Date.from(NOW))
			.build()
			.parseClaimsJws(token)
			.getBody();
	}

	private JwtProperties jwtProperties() {
		JwtProperties jwtProperties = new JwtProperties();
		ReflectionTestUtils.setField(jwtProperties, "accessSecretKeyStr", "testAccessSecretKey0123456789abcdef!!");
		ReflectionTestUtils.setField(jwtProperties, "refreshSecretKeyStr", "testRefreshSecretKey0123456789abcdef!!");
		ReflectionTestUtils.setField(jwtProperties, "accessExpiration", 1800000L);
		ReflectionTestUtils.setField(jwtProperties, "refreshExpiration", 604800000L);
		jwtProperties.init();
		return jwtProperties;
	}
}
