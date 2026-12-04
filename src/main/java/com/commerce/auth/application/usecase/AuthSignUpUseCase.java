package com.commerce.auth.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.dto.AuthSignUpCommand;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.member.application.dto.MemberRegistrationCommand;
import com.commerce.member.application.service.RegisterMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 트랜잭션을 두지 않는다. 회원 등록이 자기 트랜잭션에서 커밋된 뒤에 로그인을 만들어야, 그 뒤의 실패를
 * 회원이 생긴 것이 확실한 실패로 답할 수 있다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthSignUpUseCase {

	private final RegisterMemberService registerMemberService;
	private final AuthLoginCreateUseCase authLoginCreateUseCase;
	private final PasswordHasher passwordHasher;

	public AuthLoginResult signUp(AuthSignUpCommand command) {
		Member member = registerMemberService.register(MemberRegistrationCommand.builder()
			.email(MemberEmail.from(command.getEmail()))
			.passwordHash(passwordHasher.hash(command.getPassword()))
			.username(MemberUsername.from(command.getUsername()))
			.build());

		AuthLoginResult result;
		try {
			result = authLoginCreateUseCase.create(member);
		} catch (RuntimeException e) {
			// 로그인 저장소 장애도 여기서 바꾼다. 계약이 가입의 그 실패를 회원만 생긴 가입으로 정했다
			throw new AuthException(AuthErrorCode.MEMBER_CREATED_WITHOUT_LOGIN, e);
		}

		log.info("회원 가입 성공 memberId={}", member.getId());
		return result;
	}
}
