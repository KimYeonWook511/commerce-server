package com.commerce.auth.infrastructure.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.stream.Stream;

import javax.crypto.SecretKey;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.port.vo.RefreshTokenClaims;
import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.exception.SecurityErrorCode;
import com.commerce.common.security.exception.SecurityException;
import com.commerce.member.domain.MemberRole;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/** 거부 사례를 만드는 데 이 인스턴스의 키와 발급기를 쓰므로 인스턴스 하나로 돈다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JwtTokenValidatorTest {

	private static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");
	private static final SecretKey WRONG_KEY =
		Keys.hmacShaKeyFor("completelyDifferentWrongKey0123456789abcdef!!".getBytes());

	private final JwtProperties jwtProperties = jwtProperties();
	private final JwtTokenIssuer jwtTokenIssuer = new JwtTokenIssuer(jwtProperties, clockAt(NOW));
	private final JwtTokenValidator jwtTokenValidator = new JwtTokenValidator(jwtProperties, clockAt(NOW));

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private final Logger validatorLogger = (Logger)LoggerFactory.getLogger(JwtTokenValidator.class);

	@BeforeEach
	void captureLogs() {
		logs.list.clear();
		logs.start();
		// 같은 JVM에서 먼저 돈 Spring 테스트가 루트 수준을 WARN으로 바꿔 두면 INFO가 잡히지 않는다
		validatorLogger.setLevel(Level.INFO);
		validatorLogger.addAppender(logs);
	}

	@AfterEach
	void detachLogs() {
		validatorLogger.detachAppender(logs);
		validatorLogger.setLevel(null);
	}

	// ── access (TokenValidator) ──

	@DisplayName("유효한 access token이면 인증 컨텍스트를 반환하고 로그를 남기지 않는다")
	@Test
	void validate_whenAccessTokenValid_returnsContext() {
		// given
		String token = jwtTokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value();

		// when
		AuthenticationContext context = jwtTokenValidator.validate(token);

		// then
		assertThat(context.memberId()).isEqualTo(1L);
		assertThat(context.role()).isEqualTo(Role.ROLE_USER);
		assertThat(logs.list).isEmpty();
	}

	@DisplayName("만료된 access token은 UNAUTHORIZED이고 INFO 하나를 토큰 없이 남긴다")
	@Test
	void validate_whenAccessTokenExpired_logsInfoOnce() {
		// given
		String token = new JwtTokenIssuer(jwtProperties, clockAt(NOW.minusSeconds(1801)))
			.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value();

		// when & then
		assertUnauthorized(() -> jwtTokenValidator.validate(token));
		expectSingleLog(Level.INFO, "ACCESS_TOKEN", "EXPIRED", token);
	}

	@DisplayName("만료가 아닌 원인으로 거부된 access token은 UNAUTHORIZED이고 원인을 가르는 WARN 하나를 토큰 없이 남긴다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedAccessTokens")
	void validate_whenAccessTokenRejected_warnsReasonOnce(String reason, String token) {
		// when & then
		assertUnauthorized(() -> jwtTokenValidator.validate(token));
		expectSingleWarn("ACCESS_TOKEN", reason, token);
	}

	Stream<Arguments> rejectedAccessTokens() {
		SecretKey key = jwtProperties.getAccessSecretKey();
		return Stream.of(
			Arguments.of("SIGNATURE_OR_FORMAT", token(Map.of("sub", "1", "type", "ACCESS_TOKEN", "role", "ROLE_USER"), WRONG_KEY)),
			Arguments.of("SIGNATURE_OR_FORMAT", tamperedAccessToken()),
			Arguments.of("SIGNATURE_OR_FORMAT", "not-a-jwt"),
			Arguments.of("EMPTY", ""),
			Arguments.of("SIGNATURE_OR_FORMAT", jwtTokenIssuer.createRefreshToken(1L, "sid-1", "jti-1").value()),
			Arguments.of("TYPE", token(Map.of("sub", "1", "type", "REFRESH_TOKEN", "role", "ROLE_USER"), key)),
			Arguments.of("MEMBER_ID", token(Map.of("sub", "not-a-number", "type", "ACCESS_TOKEN", "role", "ROLE_USER"), key)),
			Arguments.of("ROLE", token(Map.of("sub", "1", "type", "ACCESS_TOKEN", "role", "ROLE_UNKNOWN"), key)),
			Arguments.of("ROLE", token(Map.of("sub", "1", "type", "ACCESS_TOKEN"), key))
		);
	}

	// ── refresh (RefreshTokenValidator) ──

	@DisplayName("유효한 refresh token이면 회원 번호·로그인 번호·토큰 번호를 반환한다")
	@Test
	void validateRefreshToken_whenValid_returnsLoginIds() {
		// given
		String token = jwtTokenIssuer.createRefreshToken(1L, "sid-1", "jti-1").value();

		// when
		RefreshTokenClaims claims = jwtTokenValidator.validateRefreshToken(token);

		// then
		assertThat(claims).isEqualTo(new RefreshTokenClaims(1L, "sid-1", "jti-1"));
		assertThat(logs.list).isEmpty();
	}

	@DisplayName("발급하고 7일이 된 refresh token은 REFRESH_TOKEN_REJECTED이고 INFO 하나를 토큰 없이 남기며 만료는 Clock으로 본다")
	@Test
	void validateRefreshToken_whenSevenDaysPassed_rejectsAndLogsInfoOnce() {
		// given
		String token = jwtTokenIssuer.createRefreshToken(1L, "sid-1", "jti-1").value();
		Instant exp = NOW.plus(Duration.ofDays(7));
		JwtTokenValidator justBefore = new JwtTokenValidator(jwtProperties, clockAt(exp.minusSeconds(1)));
		JwtTokenValidator sevenDaysLater = new JwtTokenValidator(jwtProperties, clockAt(exp));

		// when & then
		assertThat(justBefore.validateRefreshToken(token).sid()).isEqualTo("sid-1");
		assertRejected(() -> sevenDaysLater.validateRefreshToken(token));
		expectSingleLog(Level.INFO, "REFRESH_TOKEN", "EXPIRED", token);
	}

	@DisplayName("만료가 아닌 원인으로 거부된 refresh token은 REFRESH_TOKEN_REJECTED이고 원인을 가르는 WARN 하나를 토큰 없이 남긴다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedRefreshTokens")
	void validateRefreshToken_whenRejected_warnsReasonOnce(String reason, String token) {
		// when & then
		assertRejected(() -> jwtTokenValidator.validateRefreshToken(token));
		expectSingleWarn("REFRESH_TOKEN", reason, token);
	}

	Stream<Arguments> rejectedRefreshTokens() {
		SecretKey key = jwtProperties.getRefreshSecretKey();
		return Stream.of(
			Arguments.of("SIGNATURE_OR_FORMAT", token(refreshClaims("1", "sid-1", "jti-1"), WRONG_KEY)),
			Arguments.of("SIGNATURE_OR_FORMAT", "not-a-jwt"),
			Arguments.of("EMPTY", ""),
			Arguments.of("EMPTY", "   "),
			Arguments.of("TYPE", token(Map.of("sub", "1", "sid", "sid-1", "jti", "jti-1", "type", "ACCESS_TOKEN"), key)),
			Arguments.of("MEMBER_ID", token(refreshClaims("not-a-number", "sid-1", "jti-1"), key)),
			Arguments.of("SID", token(Map.of("sub", "1", "jti", "jti-1", "type", "REFRESH_TOKEN"), key)),
			Arguments.of("JTI", token(Map.of("sub", "1", "sid", "sid-1", "type", "REFRESH_TOKEN"), key))
		);
	}

	@DisplayName("access token을 refresh token 자리에 실으면 서명이 맞지 않아 REFRESH_TOKEN_REJECTED다")
	@Test
	void validateRefreshToken_whenAccessToken_rejects() {
		// given
		String token = jwtTokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value();

		// when & then
		assertRejected(() -> jwtTokenValidator.validateRefreshToken(token));
		expectSingleWarn("REFRESH_TOKEN", "SIGNATURE_OR_FORMAT", token);
	}

	// ── 로그아웃용 로그인 번호 읽기 ──

	@DisplayName("자기 만료 시각이 지난 refresh token이라도 서명 확인을 통과하면 로그인 번호를 읽는다")
	@Test
	void readLoginIdIgnoringExpiry_whenExpiredButSigned_returnsSid() {
		// given
		String token = jwtTokenIssuer.createRefreshToken(1L, "sid-1", "jti-1").value();
		JwtTokenValidator longAfter = new JwtTokenValidator(jwtProperties, clockAt(NOW.plus(Duration.ofDays(30))));

		// when & then
		assertThat(longAfter.readLoginIdIgnoringExpiry(token)).contains("sid-1");
		assertThat(logs.list).isEmpty();
	}

	@DisplayName("서명이 틀렸거나 type이 다르거나 로그인 번호가 없으면 읽을 것이 없고 원인을 WARN 하나로 남긴다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("unreadableLogoutTokens")
	void readLoginIdIgnoringExpiry_whenUnreadable_returnsEmpty(String reason, String token) {
		// given
		JwtTokenValidator longAfter = new JwtTokenValidator(jwtProperties, clockAt(NOW.plus(Duration.ofDays(30))));

		// when & then
		assertThat(longAfter.readLoginIdIgnoringExpiry(token)).isEmpty();
		expectSingleWarn("REFRESH_TOKEN", reason, token);
	}

	Stream<Arguments> unreadableLogoutTokens() {
		SecretKey key = jwtProperties.getRefreshSecretKey();
		return Stream.of(
			Arguments.of("SIGNATURE_OR_FORMAT", token(refreshClaims("1", "sid-1", "jti-1"), WRONG_KEY)),
			Arguments.of("SIGNATURE_OR_FORMAT", jwtTokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value()),
			Arguments.of("EMPTY", ""),
			Arguments.of("TYPE", token(Map.of("sub", "1", "sid", "sid-1", "type", "ACCESS_TOKEN"), key)),
			Arguments.of("SID", token(Map.of("sub", "1", "jti", "jti-1", "type", "REFRESH_TOKEN"), key))
		);
	}

	private Map<String, Object> refreshClaims(String sub, String sid, String jti) {
		return Map.of("sub", sub, "sid", sid, "jti", jti, "type", "REFRESH_TOKEN");
	}

	private String token(Map<String, Object> claims, SecretKey key) {
		JwtBuilder builder = Jwts.builder()
			.addClaims(claims)
			.setIssuedAt(Date.from(NOW))
			.setExpiration(Date.from(NOW.plusSeconds(1800)));
		return builder.signWith(key).compact();
	}

	private String tamperedAccessToken() {
		String token = jwtTokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value();
		String[] parts = token.split("\\.");
		String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
		String tamperedPayload = Base64.getUrlEncoder().withoutPadding()
			.encodeToString(payload.replace("ROLE_USER", "ROLE_ADMIN").getBytes(StandardCharsets.UTF_8));
		return parts[0] + "." + tamperedPayload + "." + parts[2];
	}

	private void assertUnauthorized(ThrowingCallable callable) {
		assertThatThrownBy(callable)
			.isInstanceOf(SecurityException.class)
			.satisfies(e -> assertThat(((SecurityException)e).getErrorCode()).isEqualTo(SecurityErrorCode.UNAUTHORIZED));
	}

	private void assertRejected(ThrowingCallable callable) {
		assertThatThrownBy(callable)
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.REFRESH_TOKEN_REJECTED));
	}

	private void expectSingleWarn(String tokenType, String reason, String token) {
		expectSingleLog(Level.WARN, tokenType, reason, token);
	}

	private void expectSingleLog(Level level, String tokenType, String reason, String token) {
		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(level);
			assertThat(event.getFormattedMessage())
				.contains("tokenType=" + tokenType, "reason=" + reason);
			if (!token.isBlank()) {
				assertThat(event.getFormattedMessage()).doesNotContain(token);
			}
		});
	}

	private static Clock clockAt(Instant instant) {
		return Clock.fixed(instant, ZoneOffset.UTC);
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
