package com.commerce.auth.presentation.http.request;

import com.commerce.auth.presentation.http.request.validation.SignUpEmail;
import com.commerce.auth.presentation.http.request.validation.SignUpPassword;
import com.commerce.auth.presentation.http.request.validation.SignUpUsername;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 역할 같은 다른 필드는 받지 않는다. 가입은 늘 일반 회원이다 */
@Getter
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class AuthSignUpRequest {

	@SignUpEmail
	private String email;

	@SignUpPassword
	private String password;

	@SignUpUsername
	private String username;

}
