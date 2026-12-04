package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.dto.AuthSignUpCommand;
import com.commerce.auth.application.dto.AuthSignUpResult;
import com.commerce.auth.application.dto.AuthTokenIssueResult;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.member.application.service.RegisterMemberService;
import com.commerce.member.application.dto.MemberRegistrationCommand;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;

@ExtendWith(MockitoExtension.class)
class AuthSignUpUseCaseTest {

	@Mock
	private RegisterMemberService registerMemberService;

	@Mock
	private AuthTokenIssueUseCase authTokenIssueUseCase;

	@Mock
	private PasswordHasher passwordHasher;

	@InjectMocks
	private AuthSignUpUseCase authSignUpUseCase;

	@DisplayName("회원가입 시 비밀번호를 해시하고 회원 등록 후 토큰을 반환한다")
	@Test
	void signUp_whenValidRequest_hashPasswordRegisterMemberAndReturnTokens() {
		// given
		AuthSignUpCommand command = AuthSignUpCommand.builder()
			.email("test@example.com")
			.password("password123")
			.username("user1")
			.build();

		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);

		given(passwordHasher.hash("password123")).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member);
		given(authTokenIssueUseCase.issue(member)).willReturn(AuthTokenIssueResult.of("access-token", "refresh-token"));

		// when
		AuthSignUpResult result = authSignUpUseCase.signUp(command);

		// then
		ArgumentCaptor<MemberRegistrationCommand> commandCaptor = ArgumentCaptor.forClass(MemberRegistrationCommand.class);
		then(registerMemberService).should().register(commandCaptor.capture());
		then(authTokenIssueUseCase).should().issue(member);
		assertThat(commandCaptor.getValue().getEmail()).isEqualTo(MemberEmail.from("test@example.com"));
		assertThat(commandCaptor.getValue().getPasswordHash()).isEqualTo("hashed-password");
		assertThat(commandCaptor.getValue().getUsername()).isEqualTo(MemberUsername.from("user1"));
		assertThat(result.getAccessToken()).isEqualTo("access-token");
		assertThat(result.getRefreshToken()).isEqualTo("refresh-token");
	}

	@DisplayName("회원가입 시 이메일과 이름을 다듬은 값으로 등록한다")
	@Test
	void signUp_whenValuesHaveSpacesAndUpperCase_registerNormalizedValues() {
		// given
		AuthSignUpCommand command = AuthSignUpCommand.builder()
			.email("  Test@Example.COM ")
			.password(" password123 ")
			.username(" user1 ")
			.build();

		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);

		given(passwordHasher.hash(" password123 ")).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member);
		given(authTokenIssueUseCase.issue(member)).willReturn(AuthTokenIssueResult.of("access-token", "refresh-token"));

		// when
		authSignUpUseCase.signUp(command);

		// then
		ArgumentCaptor<MemberRegistrationCommand> commandCaptor = ArgumentCaptor.forClass(MemberRegistrationCommand.class);
		then(registerMemberService).should().register(commandCaptor.capture());
		assertThat(commandCaptor.getValue().getEmail().getValue()).isEqualTo("test@example.com");
		assertThat(commandCaptor.getValue().getUsername().getValue()).isEqualTo("user1");
	}
}
