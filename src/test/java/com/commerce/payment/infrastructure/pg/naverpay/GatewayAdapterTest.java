package com.commerce.payment.infrastructure.pg.naverpay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgHistoryEntry;
import com.commerce.payment.application.port.dto.PgHistoryEntryType;
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.port.dto.PgOutcome;
import com.commerce.payment.application.port.dto.PgRefundResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.infrastructure.pg.naverpay.client.GatewayClient;
import com.fasterxml.jackson.databind.ObjectMapper;

@DisplayName("결제사 어댑터")
class GatewayAdapterTest {

	private static final String APPROVAL_URL = "https://test.pg/approve";
	private static final String CANCEL_URL = "https://test.pg/cancel";
	private static final String HISTORY_URL = "https://test.pg/history/{paymentId}";
	private static final String PG_PAYMENT_ID = "pg-payment-1";
	private static final String RESOLVED_HISTORY_URL = "https://test.pg/history/" + PG_PAYMENT_ID;
	private static final String PAYMENT_KEY = "payment-key-1";
	private static final String REFUND_KEY = "RF-0123456789abcdef0123456789abcd";

	private GatewayAdapter adapter;
	private MockRestServiceServer server;
	private MockRestServiceServer batchServer;
	private Payment payment;

	@BeforeEach
	void setUp() {
		Properties properties = new Properties();
		ReflectionTestUtils.setField(properties, "clientId", "client-id");
		ReflectionTestUtils.setField(properties, "clientSecret", "client-secret");
		ReflectionTestUtils.setField(properties, "chainId", "chain-id");
		ReflectionTestUtils.setField(properties, "returnUrl", "https://test.pg/return");
		ReflectionTestUtils.setField(properties, "approvalUrl", APPROVAL_URL);
		ReflectionTestUtils.setField(properties, "cancelUrl", CANCEL_URL);
		ReflectionTestUtils.setField(properties, "historyUrl", HISTORY_URL);

		ClientConfig clientConfig = new ClientConfig();
		ReflectionTestUtils.setField(clientConfig, "connectTimeoutMillis", 1000);
		ReflectionTestUtils.setField(clientConfig, "readTimeoutMillis", 1000);
		ReflectionTestUtils.setField(clientConfig, "batchReadTimeoutMillis", 500);
		RestTemplate restTemplate = clientConfig.naverPayRestTemplate();
		RestTemplate batchRestTemplate = clientConfig.naverPayBatchRestTemplate();

		server = MockRestServiceServer.bindTo(restTemplate).build();
		batchServer = MockRestServiceServer.bindTo(batchRestTemplate).build();
		adapter = new GatewayAdapter(
			new GatewayClient(properties, restTemplate, batchRestTemplate), new ObjectMapper());

		payment = Payment.start(1L, 2L, PaymentPg.NAVERPAY, PAYMENT_KEY, "idem-1", 10_000);
		payment.markInProgress(PG_PAYMENT_ID, LocalDateTime.now());
	}

	// ── 승인 호출 ────────────────────────────────────────────────

	@DisplayName("승인이 성립하면 승인 금액과 거래 번호를 함께 넘긴다")
	@Test
	void approve_whenSucceeded_carriesApprovedAmountAndTransactionId() {
		server.expect(requestTo(APPROVAL_URL))
			.andExpect(method(HttpMethod.POST))
			.andRespond(withSuccess(approveSuccessResponse(), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.paymentKey()).isEqualTo(PAYMENT_KEY);
		assertThat(result.approvedAmount()).isEqualTo(10_000);
		assertThat(result.pgTransactionId()).isEqualTo("hist-1");
	}

	@DisplayName("승인 응답에 실려 온 회원 키를 그대로 넘긴다")
	@Test
	void approve_whenSucceeded_carriesMemberKey() {
		server.expect(requestTo(APPROVAL_URL))
			.andExpect(method(HttpMethod.POST))
			.andRespond(withSuccess(approveSuccessResponse(), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.memberKey()).isEqualTo("2");
	}

	@DisplayName("결제사가 답했지만 결과가 정해지지 않으면 답을 받았다는 사실을 함께 넘긴다")
	@Test
	void approve_whenAnsweredButUnsettled_marksAnswered() {
		server.expect(requestTo(APPROVAL_URL))
			.andExpect(method(HttpMethod.POST))
			.andRespond(withSuccess(approveResponse("AlreadyComplete"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isTrue();
	}

	@DisplayName("응답을 받지 못하면 답이 없었다는 사실을 함께 넘긴다")
	@Test
	void approve_whenNotAnswered_marksUnanswered() {
		server.expect(requestTo(APPROVAL_URL))
			.andExpect(method(HttpMethod.POST))
			.andRespond(withException(new SocketTimeoutException("read timed out")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isFalse();
	}

	@DisplayName("호출 결과에 응답 원본과 결과 코드와 HTTP 상태가 함께 실린다")
	@Test
	void approve_whenResponded_carriesRawResponseAndResultCodeAndHttpStatus() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveSuccessResponse(), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.callRecord().rawResponse()).isEqualTo(approveSuccessResponse());
		assertThat(result.callRecord().resultCode()).isEqualTo("Success");
		assertThat(result.callRecord().httpStatus()).isEqualTo(200);
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.NONE);
	}

	@DisplayName("승인 호출에 결제 키와 시도 번호로 만든 멱등키가 실린다")
	@Test
	void approve_whenCalled_sendsIdempotencyKeyDerivedFromPayment() {
		server.expect(requestTo(APPROVAL_URL))
			.andExpect(header("X-NaverPay-Idempotency-Key", PAYMENT_KEY + "-1"))
			.andRespond(withSuccess(approveSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.approve(payment);

		server.verify();
	}

	@DisplayName("HTTP 성공 상태로 온 실패 코드를 실패로 다룬다")
	@Test
	void approve_whenFailureCodeArrivesWithSuccessStatus_foldsToFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse("Fail"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
		assertThat(result.callRecord().httpStatus()).isEqualTo(200);
	}

	@DisplayName("모르는 응답 코드는 실패가 아니라 결과 불명으로 접는다")
	@Test
	void approve_whenUnknownResultCode_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse("SomethingNobodyKnows"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	@DisplayName("이미 진행 중이라는 응답은 결과 불명으로 접는다")
	@Test
	void approve_whenAlreadyOnGoing_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse("AlreadyOnGoing"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	@DisplayName("승인 가능 시간이 지났다는 응답은 다시 시도할 수 없는 실패로 접는다")
	@Test
	void approve_whenTimeExpired_foldsToTerminalFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse("TimeExpired"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
	}

	@DisplayName("점검 중이라는 응답은 다시 시도할 수 있는 실패로 접는다")
	@Test
	void approve_whenMaintenanceOngoing_foldsToRetryableFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse("MaintenanceOngoing"), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
	}

	@DisplayName("서버 오류는 결과 불명으로 접는다")
	@Test
	void approve_whenServerError_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.HTTP);
		assertThat(result.callRecord().httpStatus()).isEqualTo(500);
	}

	@DisplayName("인증 거절은 다시 시도할 수 있는 실패로 접는다")
	@Test
	void approve_whenUnauthorized_foldsToRetryableFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
	}

	@DisplayName("요청 제한은 다시 시도할 수 있는 실패로 접는다")
	@Test
	void approve_whenTooManyRequests_foldsToRetryableFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
	}

	@DisplayName("그 밖의 요청 거절은 다시 시도할 수 없는 실패로 접는다")
	@Test
	void approve_whenBadRequest_foldsToTerminalFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.BAD_REQUEST));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
	}

	@DisplayName("중복 요청 응답은 상태 코드가 아니라 실려 온 본문으로 결과를 정한다")
	@Test
	void approve_whenDuplicateRequest_decidesByResponseBody() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body(approveSuccessResponse()));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.callRecord().httpStatus()).isEqualTo(409);
	}

	@DisplayName("중복 요청 응답에 본문이 없으면 실패가 아니라 결과 불명으로 접는다")
	@Test
	void approve_whenDuplicateRequestHasNoBody_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.callRecord().httpStatus()).isEqualTo(409);
	}

	@DisplayName("중복 요청 응답의 본문이 비어 있어도 결과 불명으로 접는다")
	@Test
	void approve_whenDuplicateRequestBodyIsBlank_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body("   "));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	@DisplayName("중복 요청 응답에 실려 온 본문이 실패면 실패로 정한다")
	@Test
	void approve_whenDuplicateRequestBodyIsFailure_foldsToFailure() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body(approveResponse("Fail")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
	}

	@DisplayName("연결에 실패하면 다시 시도할 수 있는 실패로 접고 연결 실패로 기록한다")
	@Test
	void approve_whenConnectionRefused_foldsToRetryableFailureWithConnectType() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withException(new ConnectException("connection refused")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.CONNECT);
		assertThat(result.callRecord().rawResponse()).isNull();
	}

	@DisplayName("응답을 읽지 못하고 끊기면 결과 불명으로 접고 시간 초과로 기록한다")
	@Test
	void approve_whenReadTimedOut_foldsToUnknownWithTimeoutType() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withException(new SocketTimeoutException("read timed out")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.TIMEOUT);
	}

	@DisplayName("응답 본문을 해석하지 못하면 결과 불명으로 접고 해석 실패로 기록한다")
	@Test
	void approve_whenBodyUnreadable_foldsToUnknownWithParseType() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess("not-a-json", MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.PARSE);
		assertThat(result.callRecord().rawResponse()).isEqualTo("not-a-json");
	}

	@DisplayName("성공 응답인데 본문이 비어 있으면 결과 불명으로 둔다")
	@Test
	void approve_whenSucceededWithoutDetail_foldsToUnknown() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess("{\"code\":\"Success\",\"message\":\"성공\"}", MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	// ── 승인 호출: 결제사가 제대로 답하지 못했나 ─────────────────────

	@DisplayName("승인 호출이 연결에 실패하면 결제사가 제대로 답하지 못한 것으로 본다")
	@Test
	void approve_whenConnectionRefused_marksGatewayFault() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withException(new ConnectException("connection refused")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("승인 호출이 읽기 제한 시간을 넘기면 결제사가 제대로 답하지 못한 것으로 본다")
	@Test
	void approve_whenReadTimedOut_marksGatewayFault() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withException(new SocketTimeoutException("read timed out")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("승인 호출이 서버 오류나 요청 제한으로 끝나면 결제사가 제대로 답하지 못한 것으로 본다")
	@ParameterizedTest(name = "HTTP {0}")
	@ValueSource(ints = {500, 503, 429})
	void approve_whenServerErrorOrTooManyRequests_marksGatewayFault(int status) {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("요청 제한은 본문이 실려 와도 결제사가 제대로 답하지 못한 것으로 본다")
	@Test
	void approve_whenTooManyRequestsWithBody_marksGatewayFault() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
				.contentType(MediaType.APPLICATION_JSON)
				.body(approveResponse("Fail")));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("성공 상태로 온 본문에서 결과 코드를 읽지 못하면 결제사가 제대로 답하지 못한 것으로 본다")
	@ParameterizedTest(name = "본문 [{0}]")
	@ValueSource(strings = {"not-a-json", "{\"message\":\"응답\"}", ""})
	void approve_whenResultCodeUnreadableWithSuccessStatus_marksGatewayFault(String body) {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isFalse();
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("요청 제한을 뺀 요청 거절과 3xx는 본문이 없어도 결제사 실패로 보지 않는다")
	@ParameterizedTest(name = "HTTP {0} → {1}")
	@CsvSource({
		"400, TERMINAL_FAILURE",
		"401, RETRYABLE_FAILURE",
		"403, RETRYABLE_FAILURE",
		"404, TERMINAL_FAILURE",
		"409, UNKNOWN",
		"301, UNKNOWN",
		"302, UNKNOWN"
	})
	void approve_whenClientErrorOrRedirectWithoutBody_doesNotMarkGatewayFault(int status, PgOutcome outcome) {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("요청 제한을 뺀 요청 거절과 3xx는 본문을 읽지 못해도 결제사 실패로 보지 않는다")
	@ParameterizedTest(name = "HTTP {0} → {1}")
	@CsvSource({
		"400, TERMINAL_FAILURE",
		"401, RETRYABLE_FAILURE",
		"403, RETRYABLE_FAILURE",
		"404, TERMINAL_FAILURE",
		"409, UNKNOWN",
		"302, UNKNOWN"
	})
	void approve_whenClientErrorOrRedirectWithUnreadableBody_doesNotMarkGatewayFault(int status, PgOutcome outcome) {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status))
				.contentType(MediaType.APPLICATION_JSON)
				.body("not-a-json"));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.answered()).isFalse();
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("결제사가 결과 코드로 답하면 거절·점검·모르는 코드라도 결제사 실패로 보지 않는다")
	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({
		"Fail, TERMINAL_FAILURE",
		"OwnerAuthFail, TERMINAL_FAILURE",
		"NotEnoughAccountBalance, TERMINAL_FAILURE",
		"MaintenanceOngoing, RETRYABLE_FAILURE",
		"TimeExpired, TERMINAL_FAILURE",
		"SomethingNobodyKnows, UNKNOWN"
	})
	void approve_whenResultCodeRead_doesNotMarkGatewayFault(String code, PgOutcome outcome) {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess(approveResponse(code), MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.answered()).isTrue();
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("성공 코드에 상세가 비어 있어도 결제사 실패로 보지 않는다")
	@Test
	void approve_whenSucceededWithoutDetail_doesNotMarkGatewayFault() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(withSuccess("{\"code\":\"Success\",\"message\":\"성공\"}", MediaType.APPLICATION_JSON));

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("읽기 제한 시간 안에 느리게 온 성공은 결제사 실패로 보지 않는다")
	@Test
	void approve_whenSlowSuccessWithinReadTimeout_doesNotMarkGatewayFault() {
		server.expect(requestTo(APPROVAL_URL))
			.andRespond(request -> {
				try {
					Thread.sleep(200);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				return withSuccess(approveSuccessResponse(), MediaType.APPLICATION_JSON).createResponse(request);
			});

		PgApproveResult result = adapter.approve(payment);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.gatewayFault()).isFalse();
	}

	// ── 취소 호출 ────────────────────────────────────────────────

	@DisplayName("취소 요청에 우리 환불 시도 키와 그 값에서 파생한 멱등키가 실린다")
	@Test
	void refund_whenCalled_sendsAttemptKeyAndDerivedIdempotencyKey() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("X-NaverPay-Idempotency-Key", refund.attemptKey()))
			.andExpect(content().formDataContains(Map.of("merchantPayTransactionKey", refund.attemptKey())))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		server.verify();
	}

	@DisplayName("취소 요청에 요청자와 사유가 결제사 값으로 실린다")
	@Test
	void refund_whenCalled_sendsRequesterAndReasonAsGatewayValues() {
		Refund memberRefund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andExpect(content().formDataContains(Map.of("cancelRequester", "1", "cancelReason", "구매자 주문 취소")))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.refund(payment, memberRefund, PgCallSource.MEMBER_REQUEST);
		server.verify();

		server.reset();
		Refund systemRefund = inProgressRefund(RefundRequester.SYSTEM, RefundReason.ORDER_NOT_PAYABLE);
		server.expect(requestTo(CANCEL_URL))
			.andExpect(content().formDataContains(Map.of("cancelRequester", "2", "cancelReason", "주문 상태로 결제를 받을 수 없어 취소")))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.refund(payment, systemRefund, PgCallSource.MEMBER_REQUEST);
		server.verify();
	}

	@DisplayName("취소 요청에 과세·면세 금액이 나뉘어 실리고 그 합이 취소 금액과 같다")
	@Test
	void refund_whenCalled_splitsTaxAmountsSummingToCancelAmount() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andExpect(content().formDataContains(
				Map.of("cancelAmount", "10000", "taxScopeAmount", "10000", "taxExScopeAmount", "0")))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		server.verify();
	}

	@DisplayName("취소 요청에 잔액 대조 값을 싣지 않는다")
	@Test
	void refund_whenCalled_doesNotSendBalanceCheckFields() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andExpect(request -> assertThat(request.getBody().toString())
				.doesNotContain("expectedRestAmount")
				.doesNotContain("checkRestAmount"))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		server.verify();
	}

	@DisplayName("취소가 성공하면 결제사 취소 거래 번호를 함께 넘긴다")
	@Test
	void refund_whenSucceeded_carriesTransactionId() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.pgTransactionId()).isEqualTo("cancel-hist-1");
		assertThat(result.callRecord().resultCode()).isEqualTo("Success");
	}

	@DisplayName("중복 요청 응답에 실려 온 본문이 성공이면 성공으로 확정한다")
	@Test
	void refund_whenDuplicateRequestBodySucceeded_foldsToSuccess() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body(cancelSuccessResponse()));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.callRecord().httpStatus()).isEqualTo(409);
	}

	@DisplayName("중복 요청 응답의 본문이 실패면 성공으로 확정하지 않는다")
	@Test
	void refund_whenDuplicateRequestBodyFailed_doesNotFoldToSuccess() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body(cancelResponse("Fail")));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
		assertThat(result.reviewCode()).isEqualTo(RefundReviewCode.REQUEST_REJECTED);
	}

	@DisplayName("완료되지 않았지만 자동으로 재처리한다는 응답은 성공으로 접는다")
	@Test
	void refund_whenGatewayWillRetryAutomatically_foldsToSuccess() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("CancelNotComplete"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 결제사 명세가 재시도하지 말고 성공으로 처리하라고 지시한다.
		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		// 그렇게 판단한 근거는 호출 기록의 응답 코드로 남는다. 환불 행에 별도 구분 값을 두지 않는다.
		assertThat(result.callRecord().resultCode()).isEqualTo("CancelNotComplete");
	}

	@DisplayName("이미 진행 중이라는 취소 응답은 결과 불명으로 접는다")
	@Test
	void refund_whenAlreadyOnGoing_foldsToUnknown() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("AlreadyOnGoing"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 우리 요청이 처리되는 중일 수 있어 실패로 볼 수 없다.
		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.reviewCode()).isNull();
	}

	@DisplayName("이미 취소된 결제라는 응답을 성공으로 접지 않고 초과 거절과 같은 검토 코드로 넘긴다")
	@Test
	void refund_whenAlreadyCanceled_foldsToTerminalFailureWithExceededReviewCode() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("AlreadyCanceled"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 성공으로 접으면 우리가 모르는 환불이 있는 경우를 덮는다. 잔여가 0이라는 뜻이라 초과와 성질이 같다.
		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
		assertThat(result.reviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
	}

	@DisplayName("환불 가능 금액을 넘는다는 거절도 같은 검토 코드로 넘겨 이력을 읽는 갈래로 보낸다")
	@Test
	void refund_whenOverRemainAmount_foldsToTerminalFailureWithExceededReviewCode() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("OverRemainAmount"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		// 결제사가 어느 코드로 답할지는 검증 순서에 달렸고 명세에 없어, 둘을 같은 부류로 다룬다.
		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
		assertThat(result.reviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
	}

	@DisplayName("앞선 취소가 처리 중이라는 거절은 다시 시도할 수 있는 실패로 접는다")
	@Test
	void refund_whenPreviousCancelInProgress_foldsToRetryableFailure() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("PreCancelNotComplete"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.reviewCode()).isNull();
	}

	@DisplayName("다시 시도할 수 없는 실패에는 검토 코드가 함께 실린다")
	@Test
	void refund_whenTerminalFailure_carriesReviewCode() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("CancelDeadlineExpired"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.TERMINAL_FAILURE);
		assertThat(result.reviewCode()).isEqualTo(RefundReviewCode.CANCEL_DEADLINE_EXPIRED);
	}

	@DisplayName("모르는 취소 응답 코드는 실패가 아니라 결과 불명으로 접는다")
	@Test
	void refund_whenUnknownResultCode_foldsToUnknown() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelResponse("SomethingNobodyKnows"), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isTrue();
	}

	@DisplayName("취소 응답을 받지 못하면 답이 없었다는 사실을 함께 넘긴다")
	@Test
	void refund_whenNotAnswered_marksUnanswered() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withException(new SocketTimeoutException("read timed out")));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isFalse();
		assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.TIMEOUT);
	}

	@DisplayName("배치에서 부르면 회원 요청 흐름보다 짧게 끊는 클라이언트를 쓴다")
	@Test
	void refund_whenCalledFromBatch_usesShorterReadTimeoutClient() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		batchServer.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(cancelSuccessResponse(), MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.BATCH);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		batchServer.verify();
	}

	// ── 취소 호출: 결제사가 제대로 답하지 못했나 ─────────────────────

	@DisplayName("취소 호출이 연결에 실패하면 결제사가 제대로 답하지 못한 것으로 보고 다시 시도할 수 있는 실패 갈래는 그대로다")
	@Test
	void refund_whenConnectionRefused_marksGatewayFault() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withException(new ConnectException("connection refused")));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.answered()).isFalse();
		assertThat(result.reviewCode()).isNull();
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("취소 응답을 받지 못하거나 읽다 실패하면 결제사가 제대로 답하지 못한 것으로 보고 결과 불명 갈래는 그대로다")
	@Test
	void refund_whenNotResponded_marksGatewayFault() {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withException(new SocketTimeoutException("read timed out")));
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withException(new IOException("boom")));

		PgRefundResult timedOut = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);
		PgRefundResult readFailed = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		for (PgRefundResult result : List.of(timedOut, readFailed)) {
			assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
			assertThat(result.answered()).isFalse();
			assertThat(result.reviewCode()).isNull();
			assertThat(result.gatewayFault()).isTrue();
		}
	}

	@DisplayName("취소 호출이 서버 오류나 요청 제한으로 끝나면 결제사가 제대로 답하지 못한 것으로 보고 갈래는 그대로다")
	@ParameterizedTest(name = "HTTP {0} → {1}")
	@CsvSource({
		"500, UNKNOWN",
		"503, UNKNOWN",
		"429, RETRYABLE_FAILURE"
	})
	void refund_whenServerErrorOrTooManyRequests_marksGatewayFault(int status, PgOutcome outcome) {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.answered()).isFalse();
		assertThat(result.reviewCode()).isNull();
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("성공 상태로 온 취소 본문이 없거나 결과 코드를 읽지 못하면 결제사가 제대로 답하지 못한 것으로 보고 결과 불명 갈래는 그대로다")
	@ParameterizedTest(name = "본문 [{0}]")
	@ValueSource(strings = {"", "not-a-json", "{\"message\":\"응답\"}"})
	void refund_whenResultCodeUnreadableWithSuccessStatus_marksGatewayFault(String body) {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered()).isFalse();
		assertThat(result.reviewCode()).isNull();
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("결제사가 취소에 결과 코드로 답하면 성공·거절·중복 요청이라도 결제사 실패로 보지 않고 갈래는 그대로다")
	@ParameterizedTest(name = "HTTP {0} {1} → {2}")
	@CsvSource({
		"200, Success, SUCCEEDED, ",
		"200, Fail, TERMINAL_FAILURE, REQUEST_REJECTED",
		"200, OverRemainAmount, TERMINAL_FAILURE, REFUNDABLE_AMOUNT_EXCEEDED",
		"200, PreCancelNotComplete, RETRYABLE_FAILURE, ",
		"200, SomethingNobodyKnows, UNKNOWN, ",
		"409, Success, SUCCEEDED, ",
		"409, Fail, TERMINAL_FAILURE, REQUEST_REJECTED"
	})
	void refund_whenResultCodeRead_doesNotMarkGatewayFault(
		int status,
		String code,
		PgOutcome outcome,
		RefundReviewCode reviewCode
	) {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		String body = "Success".equals(code) ? cancelSuccessResponse() : cancelResponse(code);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status))
				.contentType(MediaType.APPLICATION_JSON)
				.body(body));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.answered()).isTrue();
		assertThat(result.reviewCode()).isEqualTo(reviewCode);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("요청 제한을 뺀 취소 요청 거절과 3xx는 본문이 없어도 결제사 실패로 보지 않고 갈래는 그대로다")
	@ParameterizedTest(name = "HTTP {0} → {1}")
	@CsvSource({
		"409, UNKNOWN, false, ",
		"401, RETRYABLE_FAILURE, false, ",
		"403, RETRYABLE_FAILURE, false, ",
		"400, TERMINAL_FAILURE, true, REQUEST_REJECTED",
		"302, UNKNOWN, false, "
	})
	void refund_whenClientErrorOrRedirectWithoutBody_doesNotMarkGatewayFault(
		int status,
		PgOutcome outcome,
		boolean answered,
		RefundReviewCode reviewCode
	) {
		Refund refund = inProgressRefund(RefundRequester.MEMBER, RefundReason.ORDER_CANCELED);
		server.expect(requestTo(CANCEL_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgRefundResult result = adapter.refund(payment, refund, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.answered()).isEqualTo(answered);
		assertThat(result.reviewCode()).isEqualTo(reviewCode);
		assertThat(result.gatewayFault()).isFalse();
	}

	// ── 이력 조회 ────────────────────────────────────────────────

	@DisplayName("부분취소로 기록된 항목을 환불로 읽는다")
	@Test
	void readHistory_whenPartialCancelEntry_readsAsRefund() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, partialCancelEntry("SUCCESS")), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.entries()).singleElement()
			.satisfies(entry -> {
				assertThat(entry.type()).isEqualTo(PgHistoryEntryType.REFUND);
				assertThat(entry.succeeded()).isTrue();
				assertThat(entry.amount()).isEqualTo(4_000);
			});
	}

	@DisplayName("전체취소로 기록된 항목도 환불로 읽는다")
	@Test
	void readHistory_whenFullCancelEntry_readsAsRefund() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, fullCancelEntry()), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.entries()).singleElement()
			.extracting(PgHistoryEntry::type).isEqualTo(PgHistoryEntryType.REFUND);
	}

	@DisplayName("목록 순서를 뒤집어도 같은 항목을 읽어 낸다")
	@Test
	void readHistory_whenListOrderReversed_readsSameEntries() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, approvalEntry(), partialCancelEntry("SUCCESS")),
				MediaType.APPLICATION_JSON));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, partialCancelEntry("SUCCESS"), approvalEntry()),
				MediaType.APPLICATION_JSON));

		List<PgHistoryEntry> inOrder = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST).entries();
		List<PgHistoryEntry> reversed = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST).entries();

		assertThat(inOrder).containsExactlyInAnyOrderElementsOf(reversed);
		assertThat(inOrder).extracting(PgHistoryEntry::type)
			.containsExactlyInAnyOrder(PgHistoryEntryType.APPROVAL, PgHistoryEntryType.REFUND);
	}

	@DisplayName("첫 페이지를 넘는 이력도 끝까지 읽는다")
	@Test
	void readHistory_whenEntriesSpanPages_readsEveryPage() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.pageNumber").value(1))
			.andRespond(withSuccess(historyResponse(3, partialCancelEntry("FAIL")), MediaType.APPLICATION_JSON));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.pageNumber").value(2))
			.andRespond(withSuccess(historyResponse(3, partialCancelEntry("FAIL")), MediaType.APPLICATION_JSON));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.pageNumber").value(3))
			.andRespond(withSuccess(historyResponse(3, approvalEntry()), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		server.verify();
		assertThat(result.entries()).hasSize(3);
		assertThat(result.entries()).extracting(PgHistoryEntry::type)
			.contains(PgHistoryEntryType.APPROVAL);
	}

	@DisplayName("전체 페이지 수가 상한을 넘으면 읽기를 멈추고 결과를 모르는 것으로 둔다")
	@Test
	void readHistory_whenPageCountExceedsLimit_returnsUnknown() {
		// 앞부분만 모아 성공으로 돌려주면 뒤쪽에 있는 취소를 못 보고 결제를 성공으로 확정한다.
		// 목록 자체를 못 읽은 경우와 같은 취급이다.
		server.expect(ExpectedCount.once(), requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(9_999, approvalEntry()), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		server.verify();
		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	@DisplayName("환불 판정용 조회에는 취소 항목만 달라는 조건이 실린다")
	@Test
	void readHistory_whenRefundScope_requestsCancelEntriesOnly() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.approvalType").value("CANCEL"))
			.andRespond(withSuccess(historyResponse(1, partialCancelEntry("SUCCESS")), MediaType.APPLICATION_JSON));

		adapter.readHistory(payment, PgHistoryScope.REFUND_ONLY, PgCallSource.MEMBER_REQUEST);

		server.verify();
	}

	@DisplayName("승인 판정용 조회는 항목을 걸러 받지 않는다")
	@Test
	void readHistory_whenAllScope_requestsEveryEntry() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.approvalType").value("ALL"))
			.andRespond(withSuccess(historyResponse(1, approvalEntry()), MediaType.APPLICATION_JSON));

		adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		server.verify();
	}

	@DisplayName("실패한 취소 항목은 성공하지 않은 것으로 읽는다")
	@Test
	void readHistory_whenCancelEntryFailed_marksEntryNotSucceeded() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, partialCancelEntry("FAIL")), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.entries()).singleElement()
			.extracting(PgHistoryEntry::succeeded).isEqualTo(false);
	}

	@DisplayName("취소 항목에 실린 우리 환불 시도 키를 그대로 넘긴다")
	@Test
	void readHistory_whenCancelEntryCarriesAttemptKey_passesItThrough() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, cancelEntryWith("refund-key-1-1")), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.entries()).singleElement()
			.extracting(PgHistoryEntry::refundAttemptKey).isEqualTo("refund-key-1-1");
	}

	@DisplayName("우리 시도 키가 실리지 않은 취소 항목도 걸러 내지 않고 넘긴다")
	@Test
	void readHistory_whenCancelEntryHasNoAttemptKey_stillPassesItThrough() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, partialCancelEntry("SUCCESS")), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.entries()).singleElement()
			.satisfies(entry -> {
				assertThat(entry.type()).isEqualTo(PgHistoryEntryType.REFUND);
				assertThat(entry.refundAttemptKey()).isNull();
			});
	}

	@DisplayName("승인 항목에 실린 결제 키와 처리 시각을 함께 넘긴다")
	@Test
	void readHistory_whenApprovalEntry_carriesPaymentKeyAndOccurredAt() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1, approvalEntry()), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.entries()).singleElement()
			.satisfies(entry -> {
				assertThat(entry.paymentKey()).isEqualTo(PAYMENT_KEY);
				assertThat(entry.occurredAt()).isEqualTo(LocalDateTime.of(2026, 8, 15, 1, 2, 3));
				assertThat(entry.pgTransactionId()).isEqualTo("hist-1");
			});
	}

	@DisplayName("목록이 비어 있으면 성공으로 읽고 빈 목록을 넘긴다")
	@Test
	void readHistory_whenListEmpty_succeedsWithNoEntries() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.entries()).isEmpty();
	}

	@DisplayName("조회가 거절되면 빈 목록이 아니라 실패로 읽는다")
	@Test
	void readHistory_whenQueryRejected_foldsToFailureNotEmptyList() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess("{\"code\":\"InvalidMerchant\",\"message\":\"유효하지 않은 가맹점\"}",
				MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.entries()).isEmpty();
	}

	@DisplayName("이력 조회가 서버 오류로 끝나면 결과 불명으로 읽는다")
	@Test
	void readHistory_whenServerError_foldsToUnknown() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	@DisplayName("이력 조회가 끊겨도 예외를 던지지 않고 갈래로 접는다")
	@Test
	void readHistory_whenConnectionFails_returnsOutcomeWithoutThrowing() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withException(new IOException("boom")));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
	}

	// ── 이력 조회: 결제사가 제대로 답하지 못했나 ─────────────────────

	@DisplayName("이력 조회가 연결 실패나 읽기 제한 시간 초과로 끝나면 결제사가 제대로 답하지 못한 것으로 본다")
	@Test
	void readHistory_whenNotResponded_marksGatewayFault() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withException(new ConnectException("connection refused")));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withException(new SocketTimeoutException("read timed out")));

		PgHistoryResult connectFailed = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);
		PgHistoryResult timedOut = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(connectFailed.gatewayFault()).isTrue();
		assertThat(timedOut.gatewayFault()).isTrue();
	}

	@DisplayName("이력 조회가 서버 오류나 요청 제한으로 끝나면 결제사가 제대로 답하지 못한 것으로 본다")
	@ParameterizedTest(name = "HTTP {0}")
	@ValueSource(ints = {500, 503, 429})
	void readHistory_whenServerErrorOrTooManyRequests_marksGatewayFault(int status) {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("성공 상태로 온 이력 본문에서 결과 코드를 읽지 못하면 결제사가 제대로 답하지 못한 것으로 본다")
	@Test
	void readHistory_whenResultCodeUnreadableWithSuccessStatus_marksGatewayFault() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess("not-a-json", MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("앞 페이지를 읽은 뒤 다음 페이지에서 결제사가 제대로 답하지 못하면 조회 결과도 그렇게 본다")
	@Test
	void readHistory_whenLaterPageFails_marksGatewayFault() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.pageNumber").value(1))
			.andRespond(withSuccess(historyResponse(2, approvalEntry()), MediaType.APPLICATION_JSON));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andExpect(jsonPath("$.pageNumber").value(2))
			.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		server.verify();
		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.gatewayFault()).isTrue();
	}

	@DisplayName("이력 조회의 인증 거절·본문 없는 중복 요청 응답·3xx는 결제사 실패로 보지 않는다")
	@ParameterizedTest(name = "HTTP {0} → {1}")
	@CsvSource({
		"401, RETRYABLE_FAILURE",
		"403, RETRYABLE_FAILURE",
		"400, TERMINAL_FAILURE",
		"409, UNKNOWN",
		"302, UNKNOWN"
	})
	void readHistory_whenClientErrorOrRedirect_doesNotMarkGatewayFault(int status, PgOutcome outcome) {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withStatus(HttpStatus.valueOf(status)));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(outcome);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("본문을 읽을 수 없는 이력 조회의 중복 요청 응답은 결제사 실패로 보지 않는다")
	@Test
	void readHistory_whenDuplicateRequestBodyUnreadable_doesNotMarkGatewayFault() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body("not-a-json"));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("결제사가 이력 조회를 결과 코드로 거절하면 결제사 실패로 보지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"InvalidMerchant", "MaintenanceOngoing", "RequireCondition", "SomethingNobodyKnows"})
	void readHistory_whenRejectedByResultCode_doesNotMarkGatewayFault(String code) {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess("{\"code\":\"" + code + "\",\"message\":\"응답\"}", MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isNotEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.gatewayFault()).isFalse();
	}

	@DisplayName("이력을 읽었으면 목록이 비었거나 빠졌어도 결제사 실패로 보지 않는다")
	@Test
	void readHistory_whenListEmptyOrMissing_doesNotMarkGatewayFault() {
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(1), MediaType.APPLICATION_JSON));
		server.expect(requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess("{\"code\":\"Success\",\"message\":\"성공\"}", MediaType.APPLICATION_JSON));

		PgHistoryResult empty = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);
		PgHistoryResult missing = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(empty.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(empty.gatewayFault()).isFalse();
		assertThat(missing.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(missing.gatewayFault()).isFalse();
	}

	@DisplayName("이력 페이지가 상한을 넘어도 결제사 실패로 보지 않는다")
	@Test
	void readHistory_whenPageCountExceedsLimit_doesNotMarkGatewayFault() {
		server.expect(ExpectedCount.once(), requestTo(RESOLVED_HISTORY_URL))
			.andRespond(withSuccess(historyResponse(9_999, approvalEntry()), MediaType.APPLICATION_JSON));

		PgHistoryResult result = adapter.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.gatewayFault()).isFalse();
	}

	// ── 응답 조각 ────────────────────────────────────────────────

	private Refund inProgressRefund(RefundRequester requester, RefundReason reason) {
		Refund refund = Refund.open(7L, REFUND_KEY, requester, "IDEM-1", 10_000, reason);
		refund.markInProgress(LocalDateTime.now());
		ReflectionTestUtils.setField(refund, "id", 9L);
		return refund;
	}

	private String cancelSuccessResponse() {
		return """
			{"code":"Success","message":"성공","body":{"paymentId":"pg-payment-1",\
			"payHistId":"cancel-hist-1","cancelYmdt":"20260815010203","totalRestAmount":0}}""";
	}

	private String cancelResponse(String code) {
		return "{\"code\":\"" + code + "\",\"message\":\"응답\"}";
	}

	private String approveSuccessResponse() {
		return """
			{"code":"Success","message":"성공","body":{"detail":{"paymentId":"pg-payment-1",\
			"payHistId":"hist-1","merchantPayKey":"payment-key-1","merchantUserKey":"2",\
			"admissionState":"SUCCESS","admissionYmdt":"20260815010203","totalPayAmount":10000}}}""";
	}

	private String approveResponse(String code) {
		return "{\"code\":\"" + code + "\",\"message\":\"응답\"}";
	}

	private String historyResponse(int totalPageCount, String... entries) {
		return "{\"code\":\"Success\",\"message\":\"성공\",\"body\":{\"list\":["
			+ String.join(",", entries)
			+ "],\"totalCount\":" + entries.length
			+ ",\"responseCount\":" + entries.length
			+ ",\"totalPageCount\":" + totalPageCount
			+ ",\"currentPageNumber\":1}}";
	}

	private String approvalEntry() {
		return historyEntry("01", "SUCCESS", 10_000, PAYMENT_KEY, null);
	}

	private String fullCancelEntry() {
		return historyEntry("03", "SUCCESS", 10_000, PAYMENT_KEY, null);
	}

	private String partialCancelEntry(String admissionState) {
		return historyEntry("04", admissionState, 4_000, PAYMENT_KEY, null);
	}

	private String cancelEntryWith(String refundAttemptKey) {
		return historyEntry("04", "SUCCESS", 4_000, PAYMENT_KEY, refundAttemptKey);
	}

	private String historyEntry(
		String admissionTypeCode,
		String admissionState,
		int totalPayAmount,
		String merchantPayKey,
		String merchantPayTransactionKey
	) {
		String transactionKey = merchantPayTransactionKey == null ? "null" : "\"" + merchantPayTransactionKey + "\"";
		return "{\"paymentId\":\"" + PG_PAYMENT_ID + "\",\"payHistId\":\"hist-1\","
			+ "\"merchantPayKey\":\"" + merchantPayKey + "\","
			+ "\"merchantPayTransactionKey\":" + transactionKey + ","
			+ "\"admissionState\":\"" + admissionState + "\","
			+ "\"admissionTypeCode\":\"" + admissionTypeCode + "\","
			+ "\"admissionYmdt\":\"20260815010203\","
			+ "\"totalPayAmount\":" + totalPayAmount + "}";
	}
}
