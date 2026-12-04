package com.commerce.auth.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.ResultActions;

import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.auth.application.port.RefreshTokenValidator;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.application.port.vo.RefreshTokenClaims;
import com.commerce.auth.application.usecase.AuthLoginCreateUseCase;
import com.commerce.auth.application.usecase.AuthLoginUseCase;
import com.commerce.auth.application.usecase.AuthLogoutUseCase;
import com.commerce.auth.application.usecase.AuthReissueUseCase;
import com.commerce.auth.application.usecase.AuthSignUpUseCase;
import com.commerce.auth.presentation.http.filter.ReissueArrivalFilter;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.member.application.dto.MemberRegistrationCommand;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.application.service.RegisterMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.Cookie;

/**
 * 인증 usecase는 실제 것을 쓰고 그 바깥(회원 서비스·해시·토큰 발급·검증·로그인 저장소)만 mock한다.
 * 그래야 거부·실패의 응답이 실제 흐름에서 어떻게 나오는지 본다.
 */
@WebMvcTest(AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@Import({AuthSignUpUseCase.class, AuthLoginUseCase.class, AuthLoginCreateUseCase.class, AuthReissueUseCase.class,
	AuthLogoutUseCase.class, RefreshTokenCookie.class})
class AuthControllerTest {

	private static final String EMAIL = "test@example.com";
	private static final String PASSWORD = "password123";
	private static final String EMAIL_REASON = "이메일은 영문·숫자·기호로 된 50자 이하의 이메일 형식이어야 합니다";
	private static final String PASSWORD_REASON = "비밀번호는 8~20자여야 합니다";
	private static final String USERNAME_REASON = "이름은 앞뒤 공백을 빼고 1~12자여야 합니다";
	private static final Instant ARRIVED_AT = Instant.parse("2026-12-04T00:00:00Z");

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private RegisterMemberService registerMemberService;

	@MockitoBean
	private FindMemberService findMemberService;

	@MockitoBean
	private PasswordHasher passwordHasher;

	@MockitoBean
	private TokenIssuer tokenIssuer;

	@MockitoBean
	private LoginStore loginStore;

	@MockitoBean
	private TokenValidator tokenValidator;

	@MockitoBean
	private RefreshTokenValidator refreshTokenValidator;

	@DisplayName("가입이 받아들여지면 201과 access token·유효 시간·회원 정보를 주고 refresh token은 쿠키로만 준다")
	@Test
	void signUp_whenAccepted_returnsLoginEnvelopeAndCookie() throws Exception {
		// given
		given(passwordHasher.hash(PASSWORD)).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		givenTokensIssued();

		// when
		ResultActions result = mockMvc.perform(signUp(EMAIL, PASSWORD, "tester"));

		// then
		result.andExpect(status().isCreated());
		expectLoginEnvelopeAndCookie(result);
	}

	@DisplayName("로그인이 받아들여지면 200과 access token·유효 시간·회원 정보를 주고 refresh token은 쿠키로만 준다")
	@Test
	void login_whenAccepted_returnsLoginEnvelopeAndCookie() throws Exception {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member()));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		givenTokensIssued();

		// when
		ResultActions result = mockMvc.perform(login(EMAIL, PASSWORD));

		// then
		result.andExpect(status().isOk());
		expectLoginEnvelopeAndCookie(result);
	}

	@DisplayName("가입 본문에 운영자 역할을 실어도 일반 회원으로 가입된다")
	@Test
	void signUp_whenBodyCarriesAdminRole_joinsAsUser() throws Exception {
		// given
		given(passwordHasher.hash(PASSWORD)).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		givenTokensIssued();

		// when & then
		mockMvc.perform(post("/auth/signup")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"email": "test@example.com", "password": "password123", "username": "tester", "role": "ROLE_ADMIN"}
					"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.data.member.role").value("ROLE_USER"));
	}

	@DisplayName("가입 입력 제약을 어기면 INVALID_REQUEST와 그 필드의 사유를 주고 회원을 등록하지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidSignUps")
	void signUp_whenInputBreaksRule_respondsInvalidRequestWithReason(String reason, String email, String password,
		String username, String field, String expectedReason) throws Exception {
		// when
		ResultActions result = mockMvc.perform(signUp(email, password, username));

		// then
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", aMapWithSize(1)))
			.andExpect(jsonPath("$.data." + field).value(expectedReason))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
			.andExpect(content().string(not(containsString("refreshToken"))));
		then(registerMemberService).shouldHaveNoInteractions();
	}

	static Stream<Arguments> invalidSignUps() {
		return Stream.of(
			Arguments.of("형식이 아닌 이메일", "not-an-email", PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("ASCII가 아닌 글자가 있는 이메일", "김@example.com", PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("가운데 공백이 있는 이메일", "te st@example.com", PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("@ 뒤에 점이 없는 이메일", "test@example", PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("51자 이메일", "a".repeat(39) + "@example.com", PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("이메일 없음", null, PASSWORD, "tester", "email", EMAIL_REASON),
			Arguments.of("7자 비밀번호", EMAIL, "1234567", "tester", "password", PASSWORD_REASON),
			Arguments.of("21자 비밀번호", EMAIL, "123456789012345678901", "tester", "password", PASSWORD_REASON),
			Arguments.of("비밀번호 없음", EMAIL, null, "tester", "password", PASSWORD_REASON),
			Arguments.of("빈 이름", EMAIL, PASSWORD, "", "username", USERNAME_REASON),
			Arguments.of("공백뿐인 이름", EMAIL, PASSWORD, "   ", "username", USERNAME_REASON),
			Arguments.of("13자 이름", EMAIL, PASSWORD, "가나다라마바사아자차카타파", "username", USERNAME_REASON),
			Arguments.of("이름 없음", EMAIL, PASSWORD, null, "username", USERNAME_REASON)
		);
	}

	@DisplayName("로그인의 다듬은 이메일이 비었거나 비밀번호가 비었으면 INVALID_REQUEST와 그 필드의 사유를 준다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("emptyLogins")
	void login_whenValueEmpty_respondsInvalidRequestWithReason(String reason, String email, String password,
		String field, String expectedReason) throws Exception {
		// when
		ResultActions result = mockMvc.perform(login(email, password));

		// then
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", aMapWithSize(1)))
			.andExpect(jsonPath("$.data." + field).value(expectedReason))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
		then(findMemberService).shouldHaveNoInteractions();
	}

	static Stream<Arguments> emptyLogins() {
		return Stream.of(
			Arguments.of("빈 이메일", "", PASSWORD, "email", "이메일을 입력해 주세요"),
			Arguments.of("공백뿐인 이메일", "   ", PASSWORD, "email", "이메일을 입력해 주세요"),
			Arguments.of("이메일 없음", null, PASSWORD, "email", "이메일을 입력해 주세요"),
			Arguments.of("빈 비밀번호", EMAIL, "", "password", "비밀번호를 입력해 주세요"),
			Arguments.of("비밀번호 없음", EMAIL, null, "password", "비밀번호를 입력해 주세요")
		);
	}

	@DisplayName("틀린 비밀번호와 가입 제약을 어긴 값의 로그인은 없는 이메일과 상태·본문이 같은 INVALID_CREDENTIALS이고 쿠키가 없다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedLogins")
	void login_whenRejected_respondsSameAsUnknownEmail(String reason, String email, String password) throws Exception {
		// given
		given(findMemberService.findByEmail(any())).willReturn(Optional.empty());
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member()));
		given(passwordHasher.matches(anyString(), eq("hashed-password"))).willReturn(false);
		MvcResult unknownEmail = mockMvc.perform(login("nobody@example.com", PASSWORD))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
			.andReturn();

		// when
		MvcResult rejected = mockMvc.perform(login(email, password))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
			.andReturn();

		// then
		assertThat(rejected.getResponse().getStatus()).isEqualTo(unknownEmail.getResponse().getStatus());
		assertThat(rejected.getResponse().getContentAsString())
			.isEqualTo(unknownEmail.getResponse().getContentAsString());
		then(loginStore).shouldHaveNoInteractions();
	}

	static Stream<Arguments> rejectedLogins() {
		return Stream.of(
			Arguments.of("틀린 비밀번호", EMAIL, "wrongpass99"),
			Arguments.of("공백만 있는 비밀번호", EMAIL, "   "),
			Arguments.of("형식이 아닌 이메일", "not-an-email", PASSWORD),
			Arguments.of("51자 이메일", "a".repeat(39) + "@example.com", PASSWORD),
			Arguments.of("7자 비밀번호", EMAIL, "1234567"),
			Arguments.of("21자 비밀번호", EMAIL, "123456789012345678901")
		);
	}

	@DisplayName("이미 가입된 이메일의 가입은 409 EMAIL_ALREADY_REGISTERED이고 쿠키가 없다")
	@Test
	void signUp_whenEmailAlreadyRegistered_respondsConflictWithoutCookie() throws Exception {
		// given
		given(passwordHasher.hash(PASSWORD)).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class)))
			.willThrow(new MemberException(MemberErrorCode.DUPLICATE_EMAIL));

		// when & then
		mockMvc.perform(signUp(EMAIL, PASSWORD, "tester"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	@DisplayName("회원을 등록한 뒤 로그인 저장소가 실패한 가입은 500 MEMBER_CREATED_WITHOUT_LOGIN이고 쿠키가 없다")
	@Test
	void signUp_whenLoginStoreFails_respondsMemberCreatedWithoutLogin() throws Exception {
		// given
		given(passwordHasher.hash(PASSWORD)).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		givenTokensIssued();
		willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE)).given(loginStore).create(any(), any(), any());

		// when & then
		mockMvc.perform(signUp(EMAIL, PASSWORD, "tester"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("MEMBER_CREATED_WITHOUT_LOGIN"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
			.andExpect(content().string(allOf(not(containsString("refreshToken")), not(containsString("password")))));
	}

	@DisplayName("회원을 등록한 뒤 토큰 발급이 실패한 가입은 500 MEMBER_CREATED_WITHOUT_LOGIN이고 쿠키가 없다")
	@Test
	void signUp_whenTokenIssueFails_respondsMemberCreatedWithoutLogin() throws Exception {
		// given
		given(passwordHasher.hash(PASSWORD)).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		given(tokenIssuer.createAccessToken(any())).willThrow(new IllegalStateException("서명 실패"));

		// when & then
		mockMvc.perform(signUp(EMAIL, PASSWORD, "tester"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("MEMBER_CREATED_WITHOUT_LOGIN"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("로그인 저장소가 실패한 로그인은 503 LOGIN_UNAVAILABLE이고 쿠키가 없다")
	@Test
	void login_whenLoginStoreFails_respondsLoginUnavailable() throws Exception {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member()));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		givenTokensIssued();
		willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE)).given(loginStore).create(any(), any(), any());

		// when & then
		mockMvc.perform(login(EMAIL, PASSWORD))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("LOGIN_UNAVAILABLE"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	@DisplayName("토큰 발급이 실패한 로그인은 LOGIN_UNAVAILABLE이 아니라 500 INTERNAL_ERROR이고 쿠키가 없다")
	@Test
	void login_whenTokenIssueFails_respondsInternalError() throws Exception {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member()));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		given(tokenIssuer.createAccessToken(any())).willThrow(new IllegalStateException("서명 실패"));

		// when & then
		mockMvc.perform(login(EMAIL, PASSWORD))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	@DisplayName("회원 조회가 DB 오류로 실패한 로그인은 LOGIN_UNAVAILABLE이 아니라 500 INTERNAL_ERROR이고 쿠키가 없다")
	@Test
	void login_whenMemberLookupFails_respondsInternalError() throws Exception {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL)))
			.willThrow(new DataAccessResourceFailureException("connection lost"));

		// when & then
		mockMvc.perform(login(EMAIL, PASSWORD))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	@DisplayName("쿠키로 보낸 재발급이 받아들여지면 200과 access token·유효 시간·회원 정보를 주고 새 refresh token은 쿠키로만 준다")
	@Test
	void reissue_whenRotated_returnsLoginEnvelopeAndCookie() throws Exception {
		// given
		givenReissuable();
		given(loginStore.rotate(eq("sid-1"), eq("jti-1"), anyString(), eq(ARRIVED_AT), any()))
			.willReturn(LoginRotation.rotated());

		// when
		ResultActions result = mockMvc.perform(reissue().cookie(refreshCookie("old-refresh-token")));

		// then
		result.andExpect(status().isOk());
		expectLoginEnvelopeAndCookie(result);
		then(refreshTokenValidator).should().validateRefreshToken("old-refresh-token");
	}

	@DisplayName("쿠키 없이 본문이나 헤더에만 refresh token을 실은 재발급은 REFRESH_TOKEN_REJECTED이고 그 값을 읽지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("refreshTokenOutsideCookie")
	void reissue_whenRefreshTokenOutsideCookie_rejects(String where, RequestBuilder request) throws Exception {
		// when & then
		mockMvc.perform(request)
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("REFRESH_TOKEN_REJECTED"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
			.andExpect(content().string(allOf(not(containsString("refreshToken")), not(containsString("password")))));
		then(refreshTokenValidator).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	static Stream<Arguments> refreshTokenOutsideCookie() {
		return Stream.of(
			Arguments.of("본문", reissue().contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\": \"valid-refresh-token\"}")),
			Arguments.of("Authorization 헤더", reissue().header(HttpHeaders.AUTHORIZATION, "Bearer valid-refresh-token")),
			Arguments.of("refreshToken 헤더", reissue().header("refreshToken", "valid-refresh-token"))
		);
	}

	@DisplayName("검증에 실패하거나 회원이 없거나 보류·끝냄인 재발급은 모두 같은 상태·본문의 REFRESH_TOKEN_REJECTED이고 쿠키가 없다")
	@Test
	void reissue_whenRejectedAnyWay_respondsSameRejection() throws Exception {
		// given
		givenReissuable();
		given(loginStore.rotate(any(), any(), any(), any(), any()))
			.willReturn(LoginRotation.held(), LoginRotation.ended(10_500L), LoginRotation.ended(null));
		List<MvcResult> rejections = new ArrayList<>();

		// when
		for (int i = 0; i < 3; i++) {
			rejections.add(mockMvc.perform(reissue().cookie(refreshCookie("old-refresh-token"))).andReturn());
		}
		given(findMemberService.findById(1L)).willReturn(Optional.empty());
		rejections.add(mockMvc.perform(reissue().cookie(refreshCookie("old-refresh-token"))).andReturn());
		given(refreshTokenValidator.validateRefreshToken("forged"))
			.willThrow(new AuthException(AuthErrorCode.REFRESH_TOKEN_REJECTED));
		rejections.add(mockMvc.perform(reissue().cookie(refreshCookie("forged"))).andReturn());

		// then
		String expectedBody = rejections.get(0).getResponse().getContentAsString();
		assertThat(rejections).allSatisfy(rejection -> {
			assertThat(rejection.getResponse().getStatus()).isEqualTo(401);
			assertThat(rejection.getResponse().getContentAsString()).isEqualTo(expectedBody);
			assertThat(rejection.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
		});
		assertThat(expectedBody).contains("REFRESH_TOKEN_REJECTED").doesNotContain("refreshToken", "password");
	}

	@DisplayName("로그인 저장소가 실패한 재발급은 503 LOGIN_UNAVAILABLE이고 쿠키가 없다")
	@Test
	void reissue_whenLoginStoreFails_respondsLoginUnavailable() throws Exception {
		// given
		givenReissuable();
		given(loginStore.rotate(any(), any(), any(), any(), any()))
			.willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE));

		// when & then
		mockMvc.perform(reissue().cookie(refreshCookie("old-refresh-token")))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("LOGIN_UNAVAILABLE"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	@DisplayName("토큰 발급이 실패한 재발급은 500 INTERNAL_ERROR이고 쿠키가 없으며 로그인을 바꾸지 않는다")
	@Test
	void reissue_whenTokenIssueFails_respondsInternalErrorWithoutRotating() throws Exception {
		// given
		givenReissuable();
		given(tokenIssuer.createRefreshToken(any(), any(), any())).willThrow(new IllegalStateException("서명 실패"));

		// when & then
		mockMvc.perform(reissue().cookie(refreshCookie("old-refresh-token")))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("로그아웃은 쿠키의 로그인을 끝내고 200·data null과 쿠키를 지우는 Set-Cookie를 준다")
	@Test
	void logout_whenCookieCarriesLogin_endsItAndClearsCookie() throws Exception {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("refresh-token")).willReturn(Optional.of("sid-1"));

		// when
		ResultActions result = mockMvc.perform(post("/auth/logout").cookie(refreshCookie("refresh-token")));

		// then
		expectLogoutAccepted(result);
		then(loginStore).should().end("sid-1");
	}

	@DisplayName("쿠키 없이 본문이나 헤더에만 refresh token을 실은 로그아웃도 200이고 어느 로그인도 끝내지 않는다")
	@Test
	void logout_whenRefreshTokenOutsideCookie_endsNothing() throws Exception {
		// when
		ResultActions result = mockMvc.perform(post("/auth/logout")
			.header(HttpHeaders.AUTHORIZATION, "Bearer refresh-token")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"refreshToken\": \"refresh-token\"}"));

		// then
		expectLogoutAccepted(result);
		then(refreshTokenValidator).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("읽을 수 없는 쿠키의 로그아웃은 끝낼 것이 없어 200이다")
	@Test
	void logout_whenCookieUnreadable_endsNothing() throws Exception {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("forged")).willReturn(Optional.empty());

		// when
		ResultActions result = mockMvc.perform(post("/auth/logout").cookie(refreshCookie("forged")));

		// then
		expectLogoutAccepted(result);
		then(loginStore).should(never()).end(any());
	}

	@DisplayName("로그인 저장소가 실패한 로그아웃은 503 LOGIN_UNAVAILABLE이고 쿠키를 지우지 않는다")
	@Test
	void logout_whenLoginStoreFails_respondsLoginUnavailable() throws Exception {
		// given
		given(refreshTokenValidator.readLoginIdIgnoringExpiry("refresh-token")).willReturn(Optional.of("sid-1"));
		willThrow(new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE)).given(loginStore).end("sid-1");

		// when & then
		mockMvc.perform(post("/auth/logout").cookie(refreshCookie("refresh-token")))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("LOGIN_UNAVAILABLE"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
	}

	private void expectLogoutAccepted(ResultActions result) throws Exception {
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data").value(nullValue()))
			.andExpect(content().string(allOf(not(containsString("refreshToken")), not(containsString("password")))))
			.andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
				containsString("refreshToken=;"),
				containsString("Max-Age=0"),
				containsString("Path=/auth"),
				containsString("Secure"),
				containsString("HttpOnly"),
				containsString("SameSite=Strict"))));
	}

	private void givenReissuable() {
		given(refreshTokenValidator.validateRefreshToken("old-refresh-token"))
			.willReturn(new RefreshTokenClaims(1L, "sid-1", "jti-1"));
		given(findMemberService.findById(1L)).willReturn(Optional.of(member()));
		givenTokensIssued();
	}

	private static MockHttpServletRequestBuilder reissue() {
		return post("/auth/reissue").requestAttr(ReissueArrivalFilter.ARRIVED_AT, ARRIVED_AT);
	}

	private Cookie refreshCookie(String value) {
		return new Cookie("refreshToken", value);
	}

	private void expectLoginEnvelopeAndCookie(ResultActions result) throws Exception {
		result.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.accessToken").value("access-token"))
			.andExpect(jsonPath("$.data.expiresIn").value(1800))
			.andExpect(jsonPath("$.data.member.memberId").value(1L))
			.andExpect(jsonPath("$.data.member.email").value(EMAIL))
			.andExpect(jsonPath("$.data.member.username").value("tester"))
			.andExpect(jsonPath("$.data.member.role").value("ROLE_USER"))
			.andExpect(content().string(allOf(
				not(containsString("refreshToken")), not(containsString("refresh-token")),
				not(containsString("password")))))
			.andExpect(header().doesNotExist(HttpHeaders.AUTHORIZATION))
			.andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
				containsString("refreshToken=refresh-token"),
				containsString("Path=/auth"),
				containsString("Max-Age=604800"),
				containsString("Secure"),
				containsString("HttpOnly"),
				containsString("SameSite=Strict"))));
	}

	private void givenTokensIssued() {
		given(tokenIssuer.createAccessToken(any())).willReturn(
			new IssuedToken("access-token", Instant.parse("2026-12-04T00:30:00Z"), Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), anyString(), anyString())).willReturn(
			new IssuedToken("refresh-token", Instant.parse("2026-12-11T00:00:00Z"), Duration.ofDays(7)));
	}

	private RequestBuilder signUp(String email, String password,
		String username) throws Exception {
		Map<String, String> body = new HashMap<>();
		body.put("email", email);
		body.put("password", password);
		body.put("username", username);
		return post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
	}

	private RequestBuilder login(String email, String password) throws Exception {
		Map<String, String> body = new HashMap<>();
		body.put("email", email);
		body.put("password", password);
		return post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
	}

	private Member member() {
		Member member = Member.createUser(MemberEmail.from(EMAIL), "hashed-password", MemberUsername.from("tester"));
		ReflectionTestUtils.setField(member, "id", 1L);
		return member;
	}
}
