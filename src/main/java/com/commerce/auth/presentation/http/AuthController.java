package com.commerce.auth.presentation.http;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.auth.application.dto.AuthLoginCommand;
import com.commerce.auth.application.dto.AuthLoginResult;
import com.commerce.auth.application.dto.AuthSignUpCommand;
import com.commerce.auth.application.usecase.AuthLoginUseCase;
import com.commerce.auth.application.usecase.AuthSignUpUseCase;
import com.commerce.auth.presentation.http.request.AuthLoginRequest;
import com.commerce.auth.presentation.http.request.AuthSignUpRequest;
import com.commerce.auth.presentation.http.response.AuthLoginResponse;
import com.commerce.common.ApiResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** 가입·로그인은 요청의 쿠키를 읽지 않는다. 로그인돼 있다는 이유로 거부하지 않는다 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/auth")
public class AuthController {

	private final AuthSignUpUseCase authSignUpUseCase;
	private final AuthLoginUseCase authLoginUseCase;
	private final RefreshTokenCookie refreshTokenCookie;

	@PostMapping("/signup")
	public ResponseEntity<ApiResponse<AuthLoginResponse>> signUp(
		@Valid @RequestBody AuthSignUpRequest request
	) {
		AuthLoginResult result = authSignUpUseCase.signUp(
			AuthSignUpCommand.builder()
				.email(request.getEmail())
				.password(request.getPassword())
				.username(request.getUsername())
				.build()
		);
		return respond(HttpStatus.CREATED, result);
	}

	@PostMapping("/login")
	public ResponseEntity<ApiResponse<AuthLoginResponse>> login(
		@Valid @RequestBody AuthLoginRequest request
	) {
		AuthLoginResult result = authLoginUseCase.login(
			AuthLoginCommand.builder()
				.email(request.getEmail())
				.password(request.getPassword())
				.build()
		);
		return respond(HttpStatus.OK, result);
	}

	private ResponseEntity<ApiResponse<AuthLoginResponse>> respond(HttpStatus status, AuthLoginResult result) {
		return ResponseEntity.status(status)
			.header(HttpHeaders.SET_COOKIE, refreshTokenCookie.issue(result.getRefreshToken(), result.getRefreshTokenValidity()).toString())
			.body(ApiResponse.of(AuthLoginResponse.from(result)));
	}
}
