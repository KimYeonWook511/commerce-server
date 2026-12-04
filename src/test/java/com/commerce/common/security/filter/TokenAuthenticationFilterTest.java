package com.commerce.common.security.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.exception.CustomException;
import com.commerce.common.log.LogContext;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.exception.SecurityErrorCode;
import com.commerce.common.security.exception.SecurityException;
import com.commerce.common.security.port.TokenValidator;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.FilterChain;

class TokenAuthenticationFilterTest {

	private final TokenValidator tokenValidator = mock(TokenValidator.class);
	private final ObjectMapper objectMapper = new ObjectMapper();
	private final TokenAuthenticationFilter filter = new TokenAuthenticationFilter(tokenValidator, objectMapper);

	@BeforeEach
	void setUp() {
		MDC.clear();
	}

	@AfterEach
	void tearDown() {
		MDC.clear();
	}

	@DisplayName("인증 성공 시 chain.doFilter 실행 중 MDC.memberId가 set된다")
	@Test
	void authSuccess_mdcMemberIdSetDuringChain() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer valid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();

		when(tokenValidator.validate("valid-token"))
			.thenReturn(new AuthenticationContext(42L, Role.ROLE_USER));

		AtomicReference<String> mdcDuringChain = new AtomicReference<>();
		FilterChain chain = mock(FilterChain.class);
		doAnswer(invocation -> {
			mdcDuringChain.set(LogContext.getMemberId());
			return null;
		}).when(chain).doFilter(any(), any());

		filter.doFilter(request, response, chain);

		assertThat(mdcDuringChain.get()).isEqualTo("42");
	}

	@DisplayName("doFilter 완료 후에도 필터가 지우지 않아 populate된 memberId가 MDC에 남는다")
	@Test
	void afterDoFilter_mdcMemberIdRemainsPopulated() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer valid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		when(tokenValidator.validate("valid-token"))
			.thenReturn(new AuthenticationContext(42L, Role.ROLE_USER));

		filter.doFilter(request, response, chain);

		assertThat(LogContext.getMemberId()).isEqualTo("42");
	}

	@DisplayName("토큰 누락 시 401을 반환하고 MDC에 memberId가 없다")
	@Test
	void tokenMissing_unauthorizedAndNoMdc() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		filter.doFilter(request, response, chain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(LogContext.getMemberId()).isNull();
	}

	@DisplayName("인증 실패(CustomException) 시 401을 반환하고 MDC 잔류가 없다")
	@Test
	void authFailure_customException_unauthorizedAndNoMdcResidue() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer invalid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		when(tokenValidator.validate("invalid-token"))
			.thenThrow(new SecurityException(SecurityErrorCode.UNAUTHORIZED));

		filter.doFilter(request, response, chain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(LogContext.getMemberId()).isNull();
	}

	@DisplayName("검증기가 어떤 코드로 거부해도 세부 사유를 싣지 않고 UNAUTHORIZED 하나로 답한다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejections")
	void authFailure_respondsWithCommonUnauthorizedCode(CustomException rejection) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer some-token");
		MockHttpServletResponse response = new MockHttpServletResponse();

		when(tokenValidator.validate("some-token")).thenThrow(rejection);

		filter.doFilter(request, response, new MockFilterChain());

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(objectMapper.readTree(response.getContentAsString()).path("code").asText())
			.isEqualTo("UNAUTHORIZED");
		assertThat(response.getContentAsString()).doesNotContain(AuthErrorCode.REFRESH_TOKEN_REJECTED.getCode());
	}

	static Stream<CustomException> rejections() {
		return Stream.of(
			new SecurityException(SecurityErrorCode.UNAUTHORIZED),
			new AuthException(AuthErrorCode.REFRESH_TOKEN_REJECTED)
		);
	}

	@DisplayName("로그인이 필요 없는 경로는 access token이 없거나 만료됐거나 잘못돼도 토큰을 보지 않고 컨트롤러에 닿는다")
	@ParameterizedTest(name = "{0} {1}")
	@MethodSource("publicRequests")
	void publicPath_whateverAccessToken_reachesController(String path, String authorization) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
		if (authorization != null) {
			request.addHeader("Authorization", authorization);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		FilterChain chain = mock(FilterChain.class);

		filter.doFilter(request, response, chain);

		verify(chain).doFilter(request, response);
		verify(tokenValidator, never()).validate(any());
		assertThat(response.getStatus()).isEqualTo(200);
	}

	static Stream<Arguments> publicRequests() {
		List<String> paths = List.of("/products", "/products/1", "/auth/signup", "/auth/login", "/auth/reissue",
			"/auth/logout");
		List<String> authorizations = Arrays.asList(null, "Bearer expired-token", "Bearer not-a-jwt");
		return paths.stream()
			.flatMap(path -> authorizations.stream().map(authorization -> Arguments.of(path, authorization)));
	}

	@DisplayName("검증기가 거부한 토큰(서명이 틀림, 고침, refresh token)은 UNAUTHORIZED이고 컨트롤러에 닿지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"wrong-signature-token", "tampered-token", "refresh-token"})
	void rejectedToken_unauthorizedAndChainNotCalled(String token) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer " + token);
		MockHttpServletResponse response = new MockHttpServletResponse();
		FilterChain chain = mock(FilterChain.class);

		when(tokenValidator.validate(token)).thenThrow(new SecurityException(SecurityErrorCode.UNAUTHORIZED));

		filter.doFilter(request, response, chain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(objectMapper.readTree(response.getContentAsString()).path("code").asText())
			.isEqualTo("UNAUTHORIZED");
		verify(chain, never()).doFilter(any(), any());
	}

	@DisplayName("WHITELIST 경로(/products)는 MDC.put을 호출하지 않는다")
	@Test
	void whitelistPath_noMdcPut() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/products");
		MockHttpServletResponse response = new MockHttpServletResponse();

		AtomicReference<String> mdcDuringChain = new AtomicReference<>();
		FilterChain chain = mock(FilterChain.class);
		doAnswer(invocation -> {
			mdcDuringChain.set(LogContext.getMemberId());
			return null;
		}).when(chain).doFilter(any(), any());

		filter.doFilter(request, response, chain);

		assertThat(mdcDuringChain.get()).isNull();
		assertThat(LogContext.getMemberId()).isNull();
	}

	@DisplayName("chain.doFilter에서 예외가 발생하면 401로 삼키지 않고 그대로 전파하며, populate된 memberId는 남는다")
	@Test
	void chainException_propagatesAndMdcMemberIdRemainsPopulated() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer valid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();

		when(tokenValidator.validate("valid-token"))
			.thenReturn(new AuthenticationContext(42L, Role.ROLE_USER));

		FilterChain chain = mock(FilterChain.class);
		doThrow(new RuntimeException("체인 내부 예외")).when(chain).doFilter(any(), any());

		assertThatThrownBy(() -> filter.doFilter(request, response, chain))
			.isInstanceOf(RuntimeException.class)
			.hasMessage("체인 내부 예외");

		assertThat(LogContext.getMemberId()).isEqualTo("42");
	}

	@DisplayName("스레드 풀 재사용 시나리오: 이전 요청의 MDC 값이 잔류해도 새 값으로 덮어쓰고 완료 후에도 새 값이 남는다")
	@Test
	void threadPoolReuse_prevMdcValueIsOverwrittenAndRemainsPopulated() throws Exception {
		LogContext.putMemberId(999L);

		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
		request.addHeader("Authorization", "Bearer valid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();

		when(tokenValidator.validate("valid-token"))
			.thenReturn(new AuthenticationContext(99L, Role.ROLE_USER));

		AtomicReference<String> mdcDuringChain = new AtomicReference<>();
		FilterChain chain = mock(FilterChain.class);
		doAnswer(invocation -> {
			mdcDuringChain.set(LogContext.getMemberId());
			return null;
		}).when(chain).doFilter(any(), any());

		filter.doFilter(request, response, chain);

		assertThat(mdcDuringChain.get()).isEqualTo("99");
		assertThat(LogContext.getMemberId()).isEqualTo("99");
	}
}
