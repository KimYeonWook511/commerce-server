package com.commerce.auth.presentation.http.request;

import com.commerce.auth.presentation.http.request.validation.LoginEmail;

import jakarta.validation.constraints.NotEmpty;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 공백만 있는 비밀번호는 빈 것으로 보지 않는다 */
@Getter
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class AuthLoginRequest {

	@LoginEmail
	private String email;

	@NotEmpty(message = "비밀번호를 입력해 주세요")
	private String password;

}
