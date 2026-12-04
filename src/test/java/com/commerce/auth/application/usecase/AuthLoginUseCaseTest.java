package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.auth.application.dto.AuthLoginCommand;
import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.dto.AuthTokenIssueResult;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;

@ExtendWith(MockitoExtension.class)
class AuthLoginUseCaseTest {

	@Mock
	private FindMemberService findMemberService;

	@Mock
	private AuthTokenIssueUseCase authTokenIssueUseCase;

	@Mock
	private PasswordHasher passwordHasher;

	@InjectMocks
	private AuthLoginUseCase authLoginUseCase;

	@DisplayName("로그인 시 비밀번호가 일치하면 토큰을 반환한다")
	@Test
	void login_whenPasswordMatches_returnTokens() {
		// given
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);

		given(findMemberService.findByEmail(MemberEmail.from("test@example.com"))).willReturn(Optional.of(member));
		given(passwordHasher.matches("password123", "hashed-password")).willReturn(true);
		given(authTokenIssueUseCase.issue(member)).willReturn(AuthTokenIssueResult.of("access-token", "refresh-token"));

		AuthLoginCommand command = AuthLoginCommand.builder()
			.email("test@example.com")
			.password("password123")
			.build();

		// when
		AuthLoginResult result = authLoginUseCase.login(command);

		// then
		assertThat(result.getAccessToken()).isEqualTo("access-token");
		assertThat(result.getRefreshToken()).isEqualTo("refresh-token");
		then(authTokenIssueUseCase).should().issue(member);
	}

	@DisplayName("로그인 시 이메일에 해당하는 회원이 없으면 예외가 발생한다")
	@Test
	void login_whenMemberNotFound_throwException() {
		// given
		given(findMemberService.findByEmail(MemberEmail.from("test@example.com"))).willReturn(Optional.empty());

		AuthLoginCommand command = AuthLoginCommand.builder()
			.email("test@example.com")
			.password("password123")
			.build();

		// when & then
		assertThatThrownBy(() -> authLoginUseCase.login(command))
			.isInstanceOf(AuthException.class)
			.satisfies(exception -> {
				AuthException authException = (AuthException) exception;
				assertThat(authException.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_CREDENTIALS);
			});
		then(authTokenIssueUseCase).should(never()).issue(any());
	}

	@DisplayName("로그인 시 비밀번호가 불일치하면 예외가 발생한다")
	@Test
	void login_whenPasswordDoesNotMatch_throwException() {
		// given
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);

		given(findMemberService.findByEmail(MemberEmail.from("test@example.com"))).willReturn(Optional.of(member));
		given(passwordHasher.matches("password123", "hashed-password")).willReturn(false);

		AuthLoginCommand command = AuthLoginCommand.builder()
			.email("test@example.com")
			.password("password123")
			.build();

		// when & then
		assertThatThrownBy(() -> authLoginUseCase.login(command))
			.isInstanceOf(AuthException.class)
			.satisfies(exception -> {
				AuthException authException = (AuthException) exception;
				assertThat(authException.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_CREDENTIALS);
			});
		then(authTokenIssueUseCase).should(never()).issue(any());
	}

	@DisplayName("로그인 시 이메일을 다듬은 값으로 회원을 찾는다")
	@Test
	void login_whenEmailHasSpacesAndUpperCase_findByNormalizedEmail() {
		// given
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);

		given(findMemberService.findByEmail(MemberEmail.from("test@example.com"))).willReturn(Optional.of(member));
		given(passwordHasher.matches("password123", "hashed-password")).willReturn(true);
		given(authTokenIssueUseCase.issue(member)).willReturn(AuthTokenIssueResult.of("access-token", "refresh-token"));

		AuthLoginCommand command = AuthLoginCommand.builder()
			.email("  Test@Example.COM ")
			.password("password123")
			.build();

		// when
		AuthLoginResult result = authLoginUseCase.login(command);

		// then
		assertThat(result.getAccessToken()).isEqualTo("access-token");
	}

	@DisplayName("로그인 시 이메일이 가입 형식에 맞지 않으면 회원을 찾지 않고 없는 이메일과 같은 예외가 발생한다")
	@Test
	void login_whenEmailNotValidFormat_throwInvalidCredentialsWithoutLookup() {
		// given
		AuthLoginCommand command = AuthLoginCommand.builder()
			.email("test@example")
			.password("password123")
			.build();

		// when & then
		assertThatThrownBy(() -> authLoginUseCase.login(command))
			.isInstanceOf(AuthException.class)
			.satisfies(exception -> {
				AuthException authException = (AuthException) exception;
				assertThat(authException.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_CREDENTIALS);
			});
		then(findMemberService).should(never()).findByEmail(any());
	}
}
