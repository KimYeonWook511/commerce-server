package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.RefreshTokenValidator;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.auth.infrastructure.jwt.JwtProperties;
import com.commerce.auth.infrastructure.jwt.JwtTokenIssuer;
import com.commerce.auth.infrastructure.jwt.JwtTokenValidator;

@ExtendWith(MockitoExtension.class)
class AuthLogoutUseCaseTest {

	private static final Instant ISSUED_AT = Instant.parse("2026-12-04T00:00:00Z");

	@Mock
	private RefreshTokenValidator refreshTokenValidator;

	@Mock
	private LoginStore loginStore;

	@InjectMocks
	private AuthLogoutUseCase authLogoutUseCase;

	@DisplayName("쿠키의 refresh token에서 읽은 로그인을 끝낸다")
	@Test
	void logout_whenLoginIdReadable_endsLogin() {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("refresh-token")).willReturn(Optional.of("sid-1"));

		// when
		authLogoutUseCase.logout("refresh-token");

		// then
		then(loginStore).should().end("sid-1");
	}

	@DisplayName("자기 만료 시각이 지난 refresh token이라도 서명 확인을 통과하면 실제 검증기로 그 로그인을 끝낸다")
	@Test
	void logout_whenRefreshTokenExpiredButSigned_endsLogin() {
		// given
		JwtProperties jwtProperties = jwtProperties();
		String expired = new JwtTokenIssuer(jwtProperties, Clock.fixed(ISSUED_AT, ZoneOffset.UTC))
			.createRefreshToken(1L, "sid-1", "jti-1").value();
		Clock eightDaysLater = Clock.fixed(ISSUED_AT.plus(Duration.ofDays(8)), ZoneOffset.UTC);
		AuthLogoutUseCase withRealValidator =
			new AuthLogoutUseCase(new JwtTokenValidator(jwtProperties, eightDaysLater), loginStore);

		// when
		withRealValidator.logout(expired);

		// then
		then(loginStore).should().end("sid-1");
	}

	@DisplayName("읽을 수 있는 로그인이 없으면 아무것도 끝내지 않는다")
	@Test
	void logout_whenLoginIdUnreadable_endsNothing() {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("forged")).willReturn(Optional.empty());

		// when
		authLogoutUseCase.logout("forged");

		// then
		then(loginStore).should(never()).end(any());
	}

	@DisplayName("쿠키가 없으면 검증하지 않고 아무것도 끝내지 않는다")
	@Test
	void logout_whenNoCookie_endsNothing() {
		// when
		authLogoutUseCase.logout(null);

		// then
		then(refreshTokenValidator).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("로그인 저장소의 LOGIN_UNAVAILABLE은 그대로 올라간다")
	@Test
	void logout_whenLoginStoreUnavailable_propagates() {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("refresh-token")).willReturn(Optional.of("sid-1"));
		willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE)).given(loginStore).end("sid-1");

		// when & then
		assertThatThrownBy(() -> authLogoutUseCase.logout("refresh-token")).isInstanceOf(AuthException.class);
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
