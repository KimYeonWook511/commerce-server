package com.commerce.auth.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.auth.application.dto.AuthLoginCommand;
import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.port.PasswordHasher;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.member.application.service.FindMemberService;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberPasswordPolicy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthLoginUseCase {

	private final FindMemberService findMemberService;
	private final AuthLoginCreateUseCase authLoginCreateUseCase;
	private final PasswordHasher passwordHasher;

	public AuthLoginResult login(AuthLoginCommand command) {
		// 가입 제약을 어긴 값의 회원은 없으니 회원을 찾거나 bcrypt를 부르지 않고 없는 이메일과 같은 거부를 준다
		if (!MemberEmail.isValid(command.getEmail()) || !MemberPasswordPolicy.hasValidLength(command.getPassword())) {
			throw new AuthException(AuthErrorCode.INVALID_CREDENTIALS);
		}
		Member member = findMemberService.findByEmail(MemberEmail.from(command.getEmail()))
			.orElseThrow(() -> new AuthException(AuthErrorCode.INVALID_CREDENTIALS));

		if (!passwordHasher.matches(command.getPassword(), member.getPassword())) {
			throw new AuthException(AuthErrorCode.INVALID_CREDENTIALS);
		}

		AuthLoginResult result = authLoginCreateUseCase.create(member);

		log.info("로그인 성공 memberId={}", member.getId());
		return result;
	}
}
