package com.commerce.payment.presentation.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.dto.StartPaymentResult;
import com.commerce.payment.application.usecase.StartPaymentUseCase;

@WebMvcTest(PaymentController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class PaymentControllerTest {

	private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private static final String REQUEST_BODY = """
		{
		  "orderId": 1,
		  "provider": "TOSSPAYMENTS"
		}
		""";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private StartPaymentUseCase startPaymentUseCase;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("결제 시작 요청이 유효하면 결제창을 여는 값이 그대로 응답된다")
	@Test
	void startPayment_whenValidRequest_returnsCheckoutValues() throws Exception {
		stubForValidToken();
		given(startPaymentUseCase.start(any(StartPaymentCommand.class))).willReturn(
			new StartPaymentResult("PAY-1", "상품명", 1, 1000, 1000, 0));

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.message").value("OK"))
			.andExpect(jsonPath("$.data.merchantPayKey").value("PAY-1"))
			.andExpect(jsonPath("$.data.productName").value("상품명"))
			.andExpect(jsonPath("$.data.productCount").value(1))
			.andExpect(jsonPath("$.data.totalPayAmount").value(1000))
			.andExpect(jsonPath("$.data.taxScopeAmount").value(1000))
			.andExpect(jsonPath("$.data.taxExScopeAmount").value(0))
			.andExpect(jsonPath("$.data.length()").value(6));
	}

	@DisplayName("멱등키 헤더가 없으면 요청 형식 검증으로 거절된다")
	@Test
	void startPayment_whenIdempotencyKeyMissing_returnsBadRequest() throws Exception {
		stubForValidToken();

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(startPaymentUseCase).should(never()).start(any());
	}

	@DisplayName("길이 상한을 넘는 멱등키는 잘라 담지 않고 요청 형식 검증으로 거절된다")
	@Test
	void startPayment_whenIdempotencyKeyTooLong_returnsBadRequest() throws Exception {
		stubForValidToken();

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "a".repeat(65))
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(startPaymentUseCase).should(never()).start(any());
	}

	@DisplayName("한 글자 멱등키는 통과한다")
	@Test
	void startPayment_whenIdempotencyKeyIsOneCharacter_passes() throws Exception {
		stubForValidToken();
		given(startPaymentUseCase.start(any(StartPaymentCommand.class))).willReturn(
			new StartPaymentResult("PAY-1", "상품명", 1, 1000, 1000, 0));

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "a")
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isOk());

		then(startPaymentUseCase).should().start(any());
	}

	@DisplayName("길이 상한과 같은 멱등키는 통과한다")
	@Test
	void startPayment_whenIdempotencyKeyAtMaxLength_passes() throws Exception {
		stubForValidToken();
		given(startPaymentUseCase.start(any(StartPaymentCommand.class))).willReturn(
			new StartPaymentResult("PAY-1", "상품명", 1, 1000, 1000, 0));

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "a".repeat(64))
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isOk());
	}

	@DisplayName("지원하지 않는 결제 수단이면 요청이 실패한다")
	@Test
	void startPayment_whenProviderNotSupported_returnsBadRequest() throws Exception {
		stubForValidToken();
		String requestBody = """
			{
			  "orderId": 1,
			  "provider": "INVALID"
			}
			""";

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(requestBody))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("PAYMENT-400-19"));
	}

	@DisplayName("주문 ID가 없으면 요청 값 검증에 실패한다")
	@Test
	void startPayment_whenOrderIdIsNull_returnsBadRequest() throws Exception {
		stubForValidToken();
		String requestBody = """
			{
			  "provider": "TOSSPAYMENTS"
			}
			""";

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(requestBody))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.orderId").value("주문 ID는 필수입니다"));
	}

	@DisplayName("토큰이 만료·무효·비어 있어 막힌 결제 API 호출은 세부 사유 없이 UNAUTHORIZED로 답한다")
	@ParameterizedTest
	@EnumSource(value = AuthErrorCode.class, names = {"TOKEN_EXPIRED", "TOKEN_INVALID", "TOKEN_EMPTY"})
	void startPayment_whenTokenRejected_returnsUnauthorized(AuthErrorCode reason) throws Exception {
		given(tokenValidator.validate("rejected-token")).willThrow(new AuthException(reason));

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer rejected-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(startPaymentUseCase).should(never()).start(any());
	}

	@DisplayName("지운 네이버페이 경로를 로그인하지 않고 부르면 인증 예외 없이 UNAUTHORIZED로 답한다")
	@Test
	void removedNaverPayPaths_whenNotLoggedIn_returnUnauthorized() throws Exception {
		mockMvc.perform(get("/payments/naverpay/return")
				.param("resultCode", "Success")
				.param("paymentId", "pg-payment-1"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		mockMvc.perform(post("/payments/naverpay/approve")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"merchantPayKey\":\"PAY-1\",\"paymentId\":\"pg-payment-1\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	private void stubForValidToken() {
		given(tokenValidator.validate("access-token"))
			.willReturn(new AuthenticationContext(1L, Role.ROLE_USER));
	}
}
