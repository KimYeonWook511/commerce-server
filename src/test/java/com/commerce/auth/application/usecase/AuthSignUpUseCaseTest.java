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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.dto.AuthSignUpCommand;
import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.member.application.dto.MemberRegistrationCommand;
import com.commerce.member.application.service.RegisterMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;

@ExtendWith(MockitoExtension.class)
class AuthSignUpUseCaseTest {

	private static final Instant ACCESS_EXP = Instant.parse("2026-12-04T00:30:00Z");
	private static final Instant REFRESH_EXP = Instant.parse("2026-12-11T00:00:00Z");

	@Mock
	private RegisterMemberService registerMemberService;

	@Mock
	private PasswordHasher passwordHasher;

	@Mock
	private TokenIssuer tokenIssuer;

	@Mock
	private LoginStore loginStore;

	private AuthSignUpUseCase authSignUpUseCase;

	@BeforeEach
	void setUp() {
		authSignUpUseCase = new AuthSignUpUseCase(
			registerMemberService, new AuthLoginCreateUseCase(tokenIssuer, loginStore), passwordHasher);
	}

	@DisplayName("가입하면 다듬은 이메일·이름과 적은 그대로의 비밀번호 해시로 일반 회원을 등록하고 로그인을 만든다")
	@Test
	void signUp_whenValid_registersNormalizedUserAndCreatesLogin() {
		// given
		given(passwordHasher.hash(" password123 ")).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		givenTokensIssued();

		// when
		AuthLoginResult result = authSignUpUseCase.signUp(command(" Test@Example.COM ", " password123 ", " user1 "));

		// then
		ArgumentCaptor<MemberRegistrationCommand> registered = ArgumentCaptor.forClass(MemberRegistrationCommand.class);
		then(registerMemberService).should().register(registered.capture());
		assertThat(registered.getValue().getEmail().getValue()).isEqualTo("test@example.com");
		assertThat(registered.getValue().getUsername().getValue()).isEqualTo("user1");
		assertThat(registered.getValue().getPasswordHash()).isEqualTo("hashed-password");
		then(loginStore).should().create(anyString(), anyString(), eq(REFRESH_EXP));
		assertThat(result.getMember().getRole()).isEqualTo(MemberRole.ROLE_USER);
		assertThat(result.getAccessToken()).isEqualTo("access-token");
	}

	@DisplayName("회원을 등록한 뒤 로그인 저장소가 실패하면 원인을 실어 MEMBER_CREATED_WITHOUT_LOGIN을 던진다")
	@Test
	void signUp_whenLoginStoreFails_throwsMemberCreatedWithoutLogin() {
		// given
		given(passwordHasher.hash(any())).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		givenTokensIssued();
		AuthException storeFailure = new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE);
		willThrow(storeFailure).given(loginStore).create(anyString(), anyString(), any());

		// when & then
		assertThatThrownBy(() -> authSignUpUseCase.signUp(command("test@example.com", "password123", "user1")))
			.isInstanceOf(AuthException.class)
			.hasCause(storeFailure)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode())
				.isEqualTo(AuthErrorCode.MEMBER_CREATED_WITHOUT_LOGIN));
	}

	@DisplayName("회원을 등록한 뒤 토큰 발급이 실패하면 로그인을 만들지 않고 MEMBER_CREATED_WITHOUT_LOGIN을 던진다")
	@Test
	void signUp_whenTokenIssueFails_throwsMemberCreatedWithoutLoginWithoutStoring() {
		// given
		given(passwordHasher.hash(any())).willReturn("hashed-password");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willReturn(member());
		IllegalStateException issueFailure = new IllegalStateException("서명 실패");
		given(tokenIssuer.createAccessToken(any())).willThrow(issueFailure);

		// when & then
		assertThatThrownBy(() -> authSignUpUseCase.signUp(command("test@example.com", "password123", "user1")))
			.isInstanceOf(AuthException.class)
			.hasCause(issueFailure)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode())
				.isEqualTo(AuthErrorCode.MEMBER_CREATED_WITHOUT_LOGIN));
		then(loginStore).should(never()).create(any(), any(), any());
	}

	@DisplayName("이미 가입된 이메일이면 그 거부를 그대로 올리고 로그인을 만들지 않는다")
	@Test
	void signUp_whenEmailAlreadyRegistered_propagatesDuplicateEmail() {
		// given
		given(passwordHasher.hash(any())).willReturn("hashed-password");
		MemberException duplicate = new MemberException(MemberErrorCode.DUPLICATE_EMAIL);
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willThrow(duplicate);

		// when & then
		assertThatThrownBy(() -> authSignUpUseCase.signUp(command("test@example.com", "password123", "user1")))
			.isSameAs(duplicate);
		then(tokenIssuer).shouldHaveNoInteractions();
		then(loginStore).shouldHaveNoInteractions();
	}

	@DisplayName("회원 저장이 커밋됐는지 모르는 DB 오류로 끝나면 회원만 생긴 가입으로 바꾸지 않고 그대로 올린다")
	@Test
	void signUp_whenMemberSaveFails_propagatesWithoutMemberCreatedWithoutLogin() {
		// given
		given(passwordHasher.hash(any())).willReturn("hashed-password");
		DataAccessResourceFailureException dbFailure = new DataAccessResourceFailureException("connection lost");
		given(registerMemberService.register(any(MemberRegistrationCommand.class))).willThrow(dbFailure);

		// when & then
		assertThatThrownBy(() -> authSignUpUseCase.signUp(command("test@example.com", "password123", "user1")))
			.isSameAs(dbFailure);
		then(loginStore).shouldHaveNoInteractions();
	}

	private void givenTokensIssued() {
		given(tokenIssuer.createAccessToken(any()))
			.willReturn(new IssuedToken("access-token", ACCESS_EXP, Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), anyString(), anyString()))
			.willReturn(new IssuedToken("refresh-token", REFRESH_EXP, Duration.ofDays(7)));
	}

	private AuthSignUpCommand command(String email, String password, String username) {
		return AuthSignUpCommand.builder().email(email).password(password).username(username).build();
	}

	private Member member() {
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password",
			MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);
		return member;
	}
}
