package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.dto.AuthLoginCommand;
import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.auth.infrastructure.BcryptPasswordHasher;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.domain.MemberUsername;

@ExtendWith(MockitoExtension.class)
class AuthLoginUseCaseTest {

	private static final String EMAIL = "test@example.com";
	private static final String PASSWORD = "password123";
	private static final Instant ACCESS_EXP = Instant.parse("2026-12-04T00:30:00Z");
	private static final Instant REFRESH_EXP = Instant.parse("2026-12-11T00:00:00Z");

	@Mock
	private FindMemberService findMemberService;

	@Mock
	private PasswordHasher passwordHasher;

	@Mock
	private TokenIssuer tokenIssuer;

	@Mock
	private LoginStore loginStore;

	@DisplayName("비밀번호가 맞으면 로그인을 만들고 access token·유효 시간·회원 정보를 돌려준다")
	@Test
	void login_whenPasswordMatches_createsLogin() {
		// given
		Member member = member("hashed-password");
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		givenTokensIssued();

		// when
		AuthLoginResult result = useCase(passwordHasher).login(command(EMAIL, PASSWORD));

		// then
		assertThat(result.getAccessToken()).isEqualTo("access-token");
		assertThat(result.getExpiresIn()).isEqualTo(1800L);
		assertThat(result.getMember().getMemberId()).isEqualTo(1L);
		assertThat(result.getMember().getRole()).isEqualTo(MemberRole.ROLE_USER);
		then(loginStore).should().create(anyString(), anyString(), eq(REFRESH_EXP));
	}

	@DisplayName("이메일의 대소문자와 앞뒤 공백이 달라도 다듬은 이메일로 회원을 찾는다")
	@Test
	void login_whenEmailHasSpacesAndUpperCase_findsByNormalizedEmail() {
		// given
		Member member = member("hashed-password");
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		givenTokensIssued();

		// when
		AuthLoginResult result = useCase(passwordHasher).login(command("  Test@Example.COM ", PASSWORD));

		// then
		assertThat(result.getMember().getMemberId()).isEqualTo(1L);
	}

	@DisplayName("이메일로 가입한 회원이 없으면 INVALID_CREDENTIALS이고 로그인을 만들지 않는다")
	@Test
	void login_whenMemberNotFound_throwsInvalidCredentials() {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.empty());

		// when & then
		assertInvalidCredentials(() -> useCase(passwordHasher).login(command(EMAIL, PASSWORD)));
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("비밀번호가 틀리면 INVALID_CREDENTIALS이고 로그인을 만들지 않는다")
	@Test
	void login_whenPasswordDoesNotMatch_throwsInvalidCredentials() {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member("hashed-password")));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(false);

		// when & then
		assertInvalidCredentials(() -> useCase(passwordHasher).login(command(EMAIL, PASSWORD)));
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("가입 제약을 어긴 이메일·비밀번호는 회원을 찾거나 bcrypt를 부르지 않고 INVALID_CREDENTIALS다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("valuesBreakingSignUpRules")
	void login_whenValueBreaksSignUpRules_throwsInvalidCredentialsWithoutLookup(String reason, String email,
		String password) {
		// when & then
		assertInvalidCredentials(() -> useCase(passwordHasher).login(command(email, password)));
		then(findMemberService).shouldHaveNoInteractions();
		then(passwordHasher).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	static Stream<Arguments> valuesBreakingSignUpRules() {
		return Stream.of(
			Arguments.of("형식이 아닌 이메일", "test@example", PASSWORD),
			Arguments.of("51자 이메일", "a".repeat(39) + "@example.com", PASSWORD),
			Arguments.of("7자 비밀번호", EMAIL, "1234567"),
			Arguments.of("21자 비밀번호", EMAIL, "123456789012345678901"),
			Arguments.of("공백만 있는 짧은 비밀번호", EMAIL, "   "),
			Arguments.of("앞 20자가 가입한 비밀번호와 같은 긴 비밀번호", EMAIL, "abcdefghij0123456789X")
		);
	}

	@DisplayName("가입할 수 있는 가장 긴 비밀번호는 마지막 글자만 달라도 INVALID_CREDENTIALS다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("longestPasswords")
	void login_whenOnlyLastCharacterDiffers_throwsInvalidCredentials(String kind, String registered, String other) {
		// given
		PasswordHasher bcrypt = new BcryptPasswordHasher();
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL)))
			.willReturn(Optional.of(member(bcrypt.hash(registered))));

		// when & then
		assertThat(registered).hasSize(20);
		assertThat(other).hasSize(20);
		assertInvalidCredentials(() -> useCase(bcrypt).login(command(EMAIL, other)));
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("가입할 수 있는 가장 긴 비밀번호는 같은 값으로 로그인된다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("longestPasswords")
	void login_whenLongestPasswordMatches_createsLogin(String kind, String registered, String other) {
		// given
		PasswordHasher bcrypt = new BcryptPasswordHasher();
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL)))
			.willReturn(Optional.of(member(bcrypt.hash(registered))));
		givenTokensIssued();

		// when
		AuthLoginResult result = useCase(bcrypt).login(command(EMAIL, registered));

		// then
		assertThat(result.getAccessToken()).isEqualTo("access-token");
	}

	static Stream<Arguments> longestPasswords() {
		String hangul = "가나다라마바사아자차카타파하가나다라마바";
		String emoji = "😀😁😂🤣😃😄😅😆😉😊";
		return Stream.of(
			Arguments.of("3바이트 글자 20자", hangul, hangul.substring(0, 19) + "사"),
			Arguments.of("이모지 10개", emoji, emoji.substring(0, 18) + "😋")
		);
	}

	@DisplayName("회원 조회가 DB 오류로 실패하면 그 예외를 그대로 올려 로그인 저장소 장애로 답하지 않는다")
	@Test
	void login_whenMemberLookupFails_propagatesDbFailure() {
		// given
		DataAccessResourceFailureException dbFailure = new DataAccessResourceFailureException("connection lost");
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willThrow(dbFailure);

		// when & then
		assertThatThrownBy(() -> useCase(passwordHasher).login(command(EMAIL, PASSWORD))).isSameAs(dbFailure);
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("토큰 발급이 실패하면 로그인을 만들지 않고 그 예외를 그대로 올려 로그인 저장소 장애로 답하지 않는다")
	@Test
	void login_whenTokenIssueFails_propagatesWithoutStoring() {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member("hashed-password")));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		IllegalStateException issueFailure = new IllegalStateException("서명 실패");
		given(tokenIssuer.createAccessToken(any())).willThrow(issueFailure);

		// when & then
		assertThatThrownBy(() -> useCase(passwordHasher).login(command(EMAIL, PASSWORD))).isSameAs(issueFailure);
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("로그인 저장소가 실패하면 LOGIN_UNAVAILABLE을 그대로 올린다")
	@Test
	void login_whenLoginStoreFails_propagatesLoginUnavailable() {
		// given
		given(findMemberService.findByEmail(MemberEmail.from(EMAIL))).willReturn(Optional.of(member("hashed-password")));
		given(passwordHasher.matches(PASSWORD, "hashed-password")).willReturn(true);
		givenTokensIssued();
		AuthException storeFailure = new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE);
		willThrow(storeFailure).given(loginStore).create(anyString(), anyString(), any());

		// when & then
		assertThatThrownBy(() -> useCase(passwordHasher).login(command(EMAIL, PASSWORD))).isSameAs(storeFailure);
	}

	private AuthLoginUseCase useCase(PasswordHasher hasher) {
		return new AuthLoginUseCase(findMemberService, new AuthLoginCreateUseCase(tokenIssuer, loginStore), hasher);
	}

	private void givenTokensIssued() {
		given(tokenIssuer.createAccessToken(any()))
			.willReturn(new IssuedToken("access-token", ACCESS_EXP, Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), anyString(), anyString()))
			.willReturn(new IssuedToken("refresh-token", REFRESH_EXP, Duration.ofDays(7)));
	}

	private void assertInvalidCredentials(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
		assertThatThrownBy(callable)
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.INVALID_CREDENTIALS));
	}

	private AuthLoginCommand command(String email, String password) {
		return AuthLoginCommand.builder().email(email).password(password).build();
	}

	private Member member(String passwordHash) {
		Member member = Member.createUser(MemberEmail.from(EMAIL), passwordHash, MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);
		return member;
	}
}
