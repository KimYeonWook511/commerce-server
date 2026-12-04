package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;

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
import com.commerce.auth.infrastructure.jwt.JwtProperties;
import com.commerce.auth.infrastructure.jwt.JwtTokenIssuer;
import com.commerce.auth.infrastructure.jwt.JwtTokenValidator;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.domain.MemberUsername;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@ExtendWith(MockitoExtension.class)
class AuthReissueUseCaseTest {

	private static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");
	private static final Instant ARRIVED_AT = NOW;
	private static final Instant NEW_REFRESH_EXP = Instant.parse("2026-12-11T00:00:00Z");
	private static final RefreshTokenClaims CLAIMS = new RefreshTokenClaims(1L, "sid-1", "jti-1");
	private static final JwtProperties JWT_PROPERTIES = jwtProperties();

	@Mock
	private RefreshTokenValidator refreshTokenValidator;

	@Mock
	private FindMemberService findMemberService;

	@Mock
	private TokenIssuer tokenIssuer;

	@Mock
	private LoginStore loginStore;

	private AuthReissueUseCase authReissueUseCase;

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private final Logger useCaseLogger = (Logger)LoggerFactory.getLogger(AuthReissueUseCase.class);

	@BeforeEach
	void setUp() {
		authReissueUseCase = new AuthReissueUseCase(refreshTokenValidator, findMemberService, tokenIssuer, loginStore);
		logs.start();
		useCaseLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		useCaseLogger.detachAppender(logs);
	}

	@DisplayName("회원을 읽고 토큰을 모두 발급한 뒤 같은 로그인 번호·쿠키의 토큰 번호·새 토큰 번호·닿은 때·새 exp로 교체한다")
	@Test
	void reissue_whenRotated_returnsNewTokensWithCurrentMember() {
		// given
		givenReissuable(adminMember());
		given(loginStore.rotate(eq("sid-1"), eq("jti-1"), anyString(), eq(ARRIVED_AT), eq(NEW_REFRESH_EXP)))
			.willReturn(LoginRotation.rotated());

		// when
		AuthLoginResult result = authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT);

		// then
		assertThat(result.getAccessToken()).isEqualTo("access-token");
		assertThat(result.getExpiresIn()).isEqualTo(1800L);
		assertThat(result.getRefreshToken()).isEqualTo("new-refresh-token");
		assertThat(result.getMember().getRole()).isEqualTo(MemberRole.ROLE_ADMIN);
		ArgumentCaptor<String> newJti = ArgumentCaptor.forClass(String.class);
		InOrder order = inOrder(findMemberService, tokenIssuer, loginStore);
		order.verify(findMemberService).findById(1L);
		order.verify(tokenIssuer).createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_ADMIN));
		order.verify(tokenIssuer).createRefreshToken(eq(1L), eq("sid-1"), newJti.capture());
		order.verify(loginStore).rotate("sid-1", "jti-1", newJti.getValue(), ARRIVED_AT, NEW_REFRESH_EXP);
		assertThat(newJti.getValue()).isNotEqualTo("jti-1");
		assertThat(logs.list).isEmpty();
	}

	@DisplayName("보류면 로그 없이 REFRESH_TOKEN_REJECTED다")
	@Test
	void reissue_whenHeld_rejectsWithoutLog() {
		// given
		givenReissuable(member());
		given(loginStore.rotate(any(), any(), any(), any(), any())).willReturn(LoginRotation.held());

		// when & then
		assertRejected(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT));
		assertThat(logs.list).isEmpty();
	}

	@DisplayName("끝냄이면 REFRESH_TOKEN_REJECTED이고 회원 번호·로그인 번호·지난 시간을 실은 WARN 하나를 토큰 없이 남긴다")
	@Test
	void reissue_whenEnded_rejectsAndWarnsReuse() {
		// given
		givenReissuable(member());
		given(loginStore.rotate(any(), any(), any(), any(), any())).willReturn(LoginRotation.ended(10_500L));

		// when & then
		assertRejected(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT));
		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getFormattedMessage())
				.contains("memberId=1", "sid=sid-1", "elapsedMillis=10500")
				.doesNotContain("old-refresh-token", "new-refresh-token", "access-token");
		});
	}

	@DisplayName("바로 직전보다 앞의 refresh token으로 끝내 지난 시간이 빈 값이면 재사용 WARN에 빈 값으로 실린다")
	@Test
	void reissue_whenEndedWithoutElapsed_warnsEmptyElapsed() {
		// given
		givenReissuable(member());
		given(loginStore.rotate(any(), any(), any(), any(), any())).willReturn(LoginRotation.ended(null));

		// when & then
		assertRejected(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT));
		assertThat(logs.list).singleElement()
			.satisfies(event -> assertThat(event.getFormattedMessage()).endsWith("elapsedMillis="));
	}

	@DisplayName("쿠키가 없으면 검증 없이 REFRESH_TOKEN_REJECTED다")
	@Test
	void reissue_whenNoCookie_rejects() {
		// when & then
		assertRejected(() -> authReissueUseCase.reissue(null, ARRIVED_AT));
		then(refreshTokenValidator).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("refresh token의 회원이 없으면 REFRESH_TOKEN_REJECTED이고 로그인을 바꾸지 않는다")
	@Test
	void reissue_whenMemberMissing_rejectsWithoutRotating() {
		// given
		given(refreshTokenValidator.validateRefreshToken("old-refresh-token")).willReturn(CLAIMS);
		given(findMemberService.findById(1L)).willReturn(Optional.empty());

		// when & then
		assertRejected(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT));
		then(tokenIssuer).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("회원을 읽다 DB가 실패하면 그 예외가 그대로 올라가 INTERNAL_ERROR가 되고 로그인을 바꾸지 않는다")
	@Test
	void reissue_whenMemberLookupFails_propagatesWithoutRotating() {
		// given
		given(refreshTokenValidator.validateRefreshToken("old-refresh-token")).willReturn(CLAIMS);
		given(findMemberService.findById(1L)).willThrow(new DataAccessResourceFailureException("connection lost"));

		// when & then
		assertThatThrownBy(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT))
			.isInstanceOf(DataAccessResourceFailureException.class);
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("토큰 발급이 실패하면 그 예외가 그대로 올라가 INTERNAL_ERROR가 되고 로그인을 바꾸지 않는다")
	@Test
	void reissue_whenTokenIssueFails_propagatesWithoutRotating() {
		// given
		given(refreshTokenValidator.validateRefreshToken("old-refresh-token")).willReturn(CLAIMS);
		given(findMemberService.findById(1L)).willReturn(Optional.of(member()));
		given(tokenIssuer.createAccessToken(any())).willReturn(
			new IssuedToken("access-token", NOW.plusSeconds(1800), Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(any(), any(), any())).willThrow(new IllegalStateException("서명 실패"));

		// when & then
		assertThatThrownBy(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT))
			.isInstanceOf(IllegalStateException.class);
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("로그인 저장소의 LOGIN_UNAVAILABLE은 그대로 올라가고 rotate를 다시 부르지 않는다")
	@Test
	void reissue_whenLoginStoreUnavailable_propagatesWithoutRetry() {
		// given
		givenReissuable(member());
		given(loginStore.rotate(any(), any(), any(), any(), any()))
			.willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE));

		// when & then
		assertThatThrownBy(() -> authReissueUseCase.reissue("old-refresh-token", ARRIVED_AT))
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_UNAVAILABLE));
		then(loginStore).should().rotate(any(), any(), any(), any(), any());
	}

	@DisplayName("서버가 서명하지 않은 값·고친 값·access token·빈 값을 쿠키에 실은 재발급은 실제 검증기에서 REFRESH_TOKEN_REJECTED다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("forgedCookies")
	void reissue_whenCookieNotServerRefreshToken_rejects(String reason, String cookie) {
		// given
		AuthReissueUseCase withRealValidator = new AuthReissueUseCase(
			new JwtTokenValidator(JWT_PROPERTIES, Clock.fixed(NOW, ZoneOffset.UTC)), findMemberService, tokenIssuer,
			loginStore);

		// when & then
		assertRejected(() -> withRealValidator.reissue(cookie, ARRIVED_AT));
		then(findMemberService).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	static Stream<Arguments> forgedCookies() {
		JwtTokenIssuer issuer = new JwtTokenIssuer(JWT_PROPERTIES, Clock.fixed(NOW, ZoneOffset.UTC));
		String issued = issuer.createRefreshToken(1L, "sid-1", "jti-1").value();
		String[] parts = issued.split("\\.");
		String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
		String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
			.encodeToString(payload.replace("\"sub\":\"1\"", "\"sub\":\"2\"").getBytes(StandardCharsets.UTF_8))
			+ "." + parts[2];
		String unsigned = Jwts.builder()
			.setSubject("1")
			.claim("sid", "sid-1")
			.setId("jti-1")
			.claim("type", "REFRESH_TOKEN")
			.setExpiration(Date.from(NOW.plusSeconds(60)))
			.signWith(Keys.hmacShaKeyFor("someoneElsesSecretKey0123456789abcdef!!".getBytes(StandardCharsets.UTF_8)))
			.compact();
		return Stream.of(
			Arguments.of("서버가 서명하지 않은 값", unsigned),
			Arguments.of("고친 값", tampered),
			Arguments.of("access token", issuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)).value()),
			Arguments.of("빈 값", "")
		);
	}

	private void givenReissuable(Member member) {
		given(refreshTokenValidator.validateRefreshToken("old-refresh-token")).willReturn(CLAIMS);
		given(findMemberService.findById(1L)).willReturn(Optional.of(member));
		given(tokenIssuer.createAccessToken(any())).willReturn(
			new IssuedToken("access-token", NOW.plusSeconds(1800), Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), eq("sid-1"), anyString())).willReturn(
			new IssuedToken("new-refresh-token", NEW_REFRESH_EXP, Duration.ofDays(7)));
	}

	private void assertRejected(ThrowingCallable callable) {
		assertThatThrownBy(callable)
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.REFRESH_TOKEN_REJECTED));
	}

	private Member member() {
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed", MemberUsername.from("tester"));
		ReflectionTestUtils.setField(member, "id", 1L);
		return member;
	}

	private Member adminMember() {
		Member member = member();
		ReflectionTestUtils.setField(member, "role", MemberRole.ROLE_ADMIN);
		return member;
	}

	private static JwtProperties jwtProperties() {
		JwtProperties jwtProperties = new JwtProperties();
		ReflectionTestUtils.setField(jwtProperties, "accessSecretKeyStr", "testAccessSecretKey0123456789abcdef!!");
		ReflectionTestUtils.setField(jwtProperties, "refreshSecretKeyStr", "testRefreshSecretKey0123456789abcdef!!");
		ReflectionTestUtils.setField(jwtProperties, "accessExpiration", 1800000L);
		ReflectionTestUtils.setField(jwtProperties, "refreshExpiration", 604800000L);
		jwtProperties.init();
		return jwtProperties;
	}
}
