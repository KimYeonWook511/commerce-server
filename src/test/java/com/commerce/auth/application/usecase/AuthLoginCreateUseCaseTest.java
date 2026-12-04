package com.commerce.auth.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.TokenIssuer;
import com.commerce.auth.application.port.vo.IssuedToken;
import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.domain.MemberUsername;

@ExtendWith(MockitoExtension.class)
class AuthLoginCreateUseCaseTest {

	private static final Instant ACCESS_EXP = Instant.parse("2026-12-04T00:30:00Z");
	private static final Instant REFRESH_EXP = Instant.parse("2026-12-11T00:00:00Z");

	@Mock
	private TokenIssuer tokenIssuer;

	@Mock
	private LoginStore loginStore;

	@InjectMocks
	private AuthLoginCreateUseCase authLoginCreateUseCase;

	@DisplayName("토큰을 모두 발급한 뒤 refresh token에 실은 로그인 번호·토큰 번호와 만료 시각으로 로그인을 만든다")
	@Test
	void create_whenIssued_storesLoginWithRefreshTokenIds() {
		// given
		Member member = member();
		given(tokenIssuer.createAccessToken(TokenClaims.of(1L, MemberRole.ROLE_USER)))
			.willReturn(new IssuedToken("access-token", ACCESS_EXP, Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), anyString(), anyString()))
			.willReturn(new IssuedToken("refresh-token", REFRESH_EXP, Duration.ofDays(7)));

		// when
		AuthLoginResult result = authLoginCreateUseCase.create(member);

		// then
		ArgumentCaptor<String> sid = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> jti = ArgumentCaptor.forClass(String.class);
		InOrder order = inOrder(tokenIssuer, loginStore);
		order.verify(tokenIssuer).createAccessToken(any());
		order.verify(tokenIssuer).createRefreshToken(eq(1L), sid.capture(), jti.capture());
		order.verify(loginStore).create(sid.getValue(), jti.getValue(), REFRESH_EXP);
		assertThat(sid.getValue()).isNotEqualTo(jti.getValue());
		assertThat(result.getAccessToken()).isEqualTo("access-token");
		assertThat(result.getExpiresIn()).isEqualTo(1800L);
		assertThat(result.getRefreshToken()).isEqualTo("refresh-token");
		assertThat(result.getRefreshTokenValidity()).isEqualTo(Duration.ofDays(7));
		assertThat(result.getMember().getRole()).isEqualTo(MemberRole.ROLE_USER);
	}

	@DisplayName("refresh token 발급이 실패하면 로그인을 만들지 않고 그 실패를 그대로 올린다")
	@Test
	void create_whenRefreshTokenIssueFails_doesNotStoreLogin() {
		// given
		Member member = member();
		IllegalStateException failure = new IllegalStateException("서명 실패");
		given(tokenIssuer.createAccessToken(any()))
			.willReturn(new IssuedToken("access-token", ACCESS_EXP, Duration.ofMinutes(30)));
		given(tokenIssuer.createRefreshToken(eq(1L), anyString(), anyString())).willThrow(failure);

		// when & then
		assertThatThrownBy(() -> authLoginCreateUseCase.create(member)).isSameAs(failure);
		then(loginStore).should(never()).create(any(), any(), any());
	}

	private Member member() {
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-password",
			MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", 1L);
		return member;
	}
}
