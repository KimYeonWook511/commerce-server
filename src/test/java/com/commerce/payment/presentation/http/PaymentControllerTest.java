package com.commerce.payment.presentation.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.exception.SecurityErrorCode;
import com.commerce.common.security.exception.SecurityException;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.usecase.ApprovePaymentUseCase;
import com.commerce.payment.application.usecase.GetPaymentUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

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

	private static final PaymentView READY_STARTED =
		new PaymentView("PAY-000001", VisibleState.Status.READY, null, null, 1000);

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
	private GetPaymentUseCase getPaymentUseCase;

	@MockitoBean
	private ApprovePaymentUseCase approvePaymentUseCase;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("결제 시작이 받아들여지면 결제 번호·상태·결제 금액만 응답된다")
	@Test
	void startPayment_whenValidRequest_returnsPaymentNumberStatusAndAmount() throws Exception {
		stubForValidToken();
		given(startPaymentUseCase.start(any(StartPaymentCommand.class))).willReturn(READY_STARTED);

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.message").value("OK"))
			.andExpect(jsonPath("$.data.paymentNumber").value("PAY-000001"))
			.andExpect(jsonPath("$.data.status").value("READY"))
			.andExpect(jsonPath("$.data.amount").value(1000))
			.andExpect(jsonPath("$.data.length()").value(3));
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
			READY_STARTED);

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
			READY_STARTED);

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "a".repeat(64))
				.contentType(MediaType.APPLICATION_JSON)
				.content(REQUEST_BODY))
			.andExpect(status().isOk());
	}

	@DisplayName("결제 방식이 토스페이먼츠가 아니면 지원하지 않는 결제 방식이라는 거부를 받는다")
	@ParameterizedTest
	@ValueSource(strings = {"NAVERPAY", "INVALID", ""})
	void startPayment_whenProviderNotSupported_returnsPgNotSupported(String provider) throws Exception {
		stubForValidToken();
		String requestBody = """
			{
			  "orderId": 1,
			  "provider": "%s"
			}
			""".formatted(provider);

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(requestBody))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("PAYMENT_PG_NOT_SUPPORTED"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(startPaymentUseCase).should(never()).start(any());
	}

	@DisplayName("결제 방식이 없으면 요청 형식 오류다")
	@Test
	void startPayment_whenProviderMissing_returnsInvalidRequest() throws Exception {
		stubForValidToken();

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"orderId\": 1}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.provider").exists());

		then(startPaymentUseCase).should(never()).start(any());
	}

	@DisplayName("주문 번호가 양의 정수가 아니면 요청 형식 오류다")
	@ParameterizedTest
	@ValueSource(longs = {0, -1})
	void startPayment_whenOrderIdNotPositive_returnsInvalidRequest(long orderId) throws Exception {
		stubForValidToken();

		mockMvc.perform(post("/payments")
				.header("Authorization", "Bearer access-token")
				.header(IDEMPOTENCY_KEY_HEADER, "idem-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.orderId").exists());

		then(startPaymentUseCase).should(never()).start(any());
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
	@Test
	void startPayment_whenTokenRejected_returnsUnauthorized() throws Exception {
		given(tokenValidator.validate("rejected-token")).willThrow(new SecurityException(SecurityErrorCode.UNAUTHORIZED));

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

	@DisplayName("결제 상태 조회는 실패의 거절 사유를 싣고 결제 금액은 싣지 않는다")
	@Test
	void getPayment_whenFailed_returnsStatusWithFailureReason() throws Exception {
		stubForValidToken();
		given(getPaymentUseCase.get(1L, "PAY-000001")).willReturn(
			new PaymentView("PAY-000001", VisibleState.Status.FAILED, "카드 한도 초과", null, null));

		mockMvc.perform(get("/payments/PAY-000001")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.paymentNumber").value("PAY-000001"))
			.andExpect(jsonPath("$.data.status").value("FAILED"))
			.andExpect(jsonPath("$.data.failureReason").value("카드 한도 초과"))
			.andExpect(jsonPath("$.data.length()").value(3));
	}

	@DisplayName("받아들이지 않음은 실패와 다른 상태로 돌려줄 금액과 함께 응답된다")
	@Test
	void getPayment_whenRejected_returnsStatusWithRefundAmount() throws Exception {
		stubForValidToken();
		given(getPaymentUseCase.get(1L, "PAY-000001")).willReturn(
			new PaymentView("PAY-000001", VisibleState.Status.REJECTED, null, 5000, null));

		mockMvc.perform(get("/payments/PAY-000001")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.status").value("REJECTED"))
			.andExpect(jsonPath("$.data.refundAmount").value(5000))
			.andExpect(jsonPath("$.data.length()").value(3));
	}

	@DisplayName("결제를 찾지 못하면 결제 없음으로 답한다")
	@Test
	void getPayment_whenNotFound_returnsPaymentNotFound() throws Exception {
		stubForValidToken();
		given(getPaymentUseCase.get(1L, "PAY-000001"))
			.willThrow(new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

		mockMvc.perform(get("/payments/PAY-000001")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
	}

	@DisplayName("로그인하지 않은 결제 상태 조회는 결제 없음이 아니라 UNAUTHORIZED를 받는다")
	@Test
	void getPayment_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(get("/payments/PAY-000001"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(getPaymentUseCase).should(never()).get(any(), any());
	}

	@DisplayName("승인 요청이 처리되면 결제 번호와 바깥에 보이는 상태가 응답된다")
	@Test
	void approvePayment_whenValidRequest_returnsView() throws Exception {
		stubForValidToken();
		given(approvePaymentUseCase.approve(1L, "PAY-000001", "pg-key-1", 1000)).willReturn(
			new PaymentView("PAY-000001", VisibleState.Status.SUCCEEDED, null, null, null));

		mockMvc.perform(approveRequest("pg-key-1", "1000"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.paymentNumber").value("PAY-000001"))
			.andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data.length()").value(2));
	}

	@DisplayName("결제 키는 한 글자부터 200자까지 통과한다")
	@ParameterizedTest
	@ValueSource(ints = {1, 200})
	void approvePayment_whenPaymentKeyWithinLimit_passes(int length) throws Exception {
		stubForValidToken();
		String paymentKey = "k".repeat(length);
		given(approvePaymentUseCase.approve(1L, "PAY-000001", paymentKey, 1000)).willReturn(
			new PaymentView("PAY-000001", VisibleState.Status.PENDING, null, null, null));

		mockMvc.perform(approveRequest(paymentKey, "1000"))
			.andExpect(status().isOk());

		then(approvePaymentUseCase).should().approve(1L, "PAY-000001", paymentKey, 1000);
	}

	@DisplayName("결제 키가 비었거나 200자를 넘으면 잘라 담지 않고 요청 형식 오류다")
	@ParameterizedTest
	@ValueSource(ints = {0, 201})
	void approvePayment_whenPaymentKeyOutOfLimit_returnsInvalidRequest(int length) throws Exception {
		stubForValidToken();

		mockMvc.perform(approveRequest("k".repeat(length), "1000"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.paymentKey").exists());

		then(approvePaymentUseCase).should(never()).approve(any(), any(), any(), anyInt());
	}

	@DisplayName("결제창 금액이 없거나 양의 정수가 아니면 요청 형식 오류다")
	@ParameterizedTest
	@ValueSource(strings = {"null", "0", "-1"})
	void approvePayment_whenAmountInvalid_returnsInvalidRequest(String amount) throws Exception {
		stubForValidToken();

		mockMvc.perform(approveRequest("pg-key-1", amount))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.amount").exists());

		then(approvePaymentUseCase).should(never()).approve(any(), any(), any(), anyInt());
	}

	@DisplayName("승인 요청 본문에 결제 키나 결제창 금액이 빠져 있으면 요청 형식 오류다")
	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
		"{\"amount\": 1000}|paymentKey",
		"{\"paymentKey\": \"pg-key-1\"}|amount"
	})
	void approvePayment_whenFieldAbsent_returnsInvalidRequest(String body, String absentField) throws Exception {
		stubForValidToken();

		mockMvc.perform(post("/payments/PAY-000001/approve")
				.header("Authorization", "Bearer access-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data." + absentField).exists());

		then(approvePaymentUseCase).should(never()).approve(any(), any(), any(), anyInt());
	}

	@DisplayName("로그인하지 않은 승인 요청은 결제 없음이 아니라 UNAUTHORIZED를 받고 시도에 닿지 않는다")
	@Test
	void approvePayment_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(post("/payments/PAY-000001/approve")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"paymentKey\": \"pg-key-1\", \"amount\": 1000}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(approvePaymentUseCase).should(never()).approve(any(), any(), any(), anyInt());
	}

	@DisplayName("결제사 장애로 승인을 보내지 못하면 503과 결제사 장애 코드로 답한다")
	@Test
	void approvePayment_whenGatewayUnavailable_returnsServiceUnavailable() throws Exception {
		stubForValidToken();
		given(approvePaymentUseCase.approve(anyLong(), eq("PAY-000001"), anyString(), anyInt()))
			.willThrow(new PaymentException(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE));

		mockMvc.perform(approveRequest("pg-key-1", "1000"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("PAYMENT_PG_UNAVAILABLE"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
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

	private RequestBuilder approveRequest(String paymentKey, String amount) {
		return post("/payments/PAY-000001/approve")
			.header("Authorization", "Bearer access-token")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"" + paymentKey + "\", \"amount\": " + amount + "}");
	}

	private void stubForValidToken() {
		given(tokenValidator.validate("access-token"))
			.willReturn(new AuthenticationContext(1L, Role.ROLE_USER));
	}
}
