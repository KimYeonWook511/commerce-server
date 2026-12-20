package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.infrastructure.pg.toss.FakeTossServer.ReceivedRequest;
import com.commerce.payment.infrastructure.pg.toss.FakeTossServer.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.core.read.ListAppender;

/**
 * 토스 응답을 흉내 낸 HTTP 서버로 어댑터를 불러, 답을 어느 갈래로 나누는지와 서킷이 실패로 셀 값인지, 승인이
 * 저절로 다시 나가지 않는지, 시크릿 키와 응답 원본이 로그와 호출 기록에 남지 않는지 본다.
 */
@DisplayName("토스 어댑터")
class TossPaymentGatewayAdapterTest {

	private static final String CONFIRM_PATH = "/v1/payments/confirm";

	/** 형식만 흉내 낸 가짜 키 */
	private static final String FAKE_SECRET_KEY = "test_sk_FakeSecretForAdapterTest01";
	private static final String FAKE_SECRET_BASE64 =
		Base64.getEncoder().encodeToString((FAKE_SECRET_KEY + ":").getBytes(StandardCharsets.UTF_8));

	private static final String PAYMENT_NUMBER = "PAY-01ADAPTERTEST";
	private static final String PG_PAYMENT_KEY = "tgen_20261203adaptertest";
	private static final String TRANSACTION_KEY = "txkey-1";
	private static final long AMOUNT = 1_000;
	private static final long LARGE_AMOUNT = 2_970_000_000L;

	private static final String PHONE_NUMBER = "01099998888";
	private static final String ACCOUNT_NUMBER = "11122233344455";
	private static final String ACCOUNT_HOLDER = "홍길동";
	private static final String RECEIPT_URL = "https://dashboard.example/receipt/secret-receipt";

	private static final Duration CONNECT_TIMEOUT = Duration.ofMillis(500);
	private static final Duration READ_TIMEOUT = Duration.ofMillis(400);
	private static final Duration BATCH_READ_TIMEOUT = Duration.ofMillis(150);
	private static final Duration REFUND_BATCH_READ_TIMEOUT = Duration.ofMillis(800);

	private final ObjectMapper objectMapper = new ObjectMapper();

	private FakeTossServer server;
	private TossPaymentGatewayAdapter adapter;
	private Payment payment;

	private Logger rootLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		server = new FakeTossServer();
		adapter = adapterFor(server.baseUrl());
		payment = Payment.start(1L, 2L, PaymentPg.TOSSPAYMENTS, PAYMENT_NUMBER, "idem-1", AMOUNT);
		payment.markInProgress(PG_PAYMENT_KEY, LocalDateTime.now());

		rootLogger = (Logger)LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		logs = new ListAppender<>();
		logs.start();
		rootLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() throws IOException {
		rootLogger.detachAppender(logs);
		server.close();
	}

	@Nested
	@DisplayName("승인")
	class Approve {

		@DisplayName("DONE이고 금액이 1 이상이며 결제 번호·결제 키가 있으면 승인이고 그 값을 옮긴다")
		@Test
		void approve_whenDoneWithValidValues_isApproved() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.APPROVED);
			assertThat(result.gatewayFault()).isFalse();
			assertThat(result.payment().paymentNumber()).isEqualTo(PAYMENT_NUMBER);
			assertThat(result.payment().pgPaymentKey()).isEqualTo(PG_PAYMENT_KEY);
			assertThat(result.payment().amount()).isEqualTo(AMOUNT);
			assertThat(result.payment().method()).isEqualTo(PgMethod.CARD);
			assertThat(result.payment().pgTransactionId()).isEqualTo(TRANSACTION_KEY);
		}

		@DisplayName("결제 키·결제 번호·금액을 본문에, 결제 번호를 멱등키로, 시크릿 키를 Basic 인증으로 싣는다")
		@Test
		void approve_sendsBodyIdempotencyKeyAndBasicAuthorization() throws Exception {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));

			adapter.approve(payment, 900, PgCallSource.MEMBER_REQUEST);

			ReceivedRequest request = server.received().get(0);
			assertThat(request.method()).isEqualTo("POST");
			assertThat(request.path()).isEqualTo(CONFIRM_PATH);
			assertThat(request.headers()).containsEntry("idempotency-key", PAYMENT_NUMBER);
			assertThat(request.headers()).containsEntry("authorization", "Basic " + FAKE_SECRET_BASE64);
			assertThat(request.headers()).containsKey("content-length");
			JsonNode body = objectMapper.readTree(request.body());
			assertThat(body.get("paymentKey").asText()).isEqualTo(PG_PAYMENT_KEY);
			assertThat(body.get("orderId").asText()).isEqualTo(PAYMENT_NUMBER);
			assertThat(body.get("amount").asInt()).isEqualTo(900);
		}

		@DisplayName("int 상한을 넘는 금액을 본문에 그대로 싣고, 그 금액의 DONE 답을 같은 금액의 승인으로 읽는다")
		@Test
		void approve_whenAmountExceedsInt_sendsAndReadsFullAmount() throws Exception {
			server.reply(Reply.of(200,
				paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, LARGE_AMOUNT, LARGE_AMOUNT, "카드")));

			PgApproveResult result = adapter.approve(payment, LARGE_AMOUNT, PgCallSource.MEMBER_REQUEST);

			JsonNode body = objectMapper.readTree(server.received().get(0).body());
			assertThat(body.get("amount").asLong()).isEqualTo(LARGE_AMOUNT);
			assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.APPROVED);
			assertThat(result.payment().amount()).isEqualTo(LARGE_AMOUNT);
		}

		@DisplayName("결제수단은 카드면 CARD, 간편결제면 EASY_PAY, 그 밖과 빈 값은 OTHER다")
		@ParameterizedTest(name = "{0} → {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#methods")
		void approve_mapsMethod(String method, PgMethod expected) {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, method)));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertThat(result.payment().method()).isEqualTo(expected);
		}

		@DisplayName("정상 경로에서 나올 수 없는 승인 값은 승인으로 나누지 않는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#impossibleApprovals")
		void approve_whenApprovalValuesImpossible_isUndetermined(String description, String body) {
			server.reply(Reply.of(200, body));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertUndetermined(result, true, false, null, false);
		}

		@DisplayName("200인데 DONE이 아니면 판단할 수 없음이다")
		@Test
		void approve_whenOkButNotDone_isUndetermined() {
			server.reply(Reply.of(200, paymentBody("IN_PROGRESS", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, null)));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST), true, false, null, false);
		}

		@DisplayName("200 본문을 읽지 못하면 판단할 수 없음이고 호출 기록에는 상태와 본문 길이만 남는다")
		@Test
		void approve_whenOkBodyUnreadable_isUndeterminedWithStatusAndLength() throws Exception {
			String unreadable = "<html>" + PHONE_NUMBER + "</html>";
			server.reply(Reply.of(200, unreadable));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertUndetermined(result, true, false, null, false);
			PgCallRecord record = result.callRecord();
			assertThat(record.errorType()).isEqualTo(PgErrorType.PARSE);
			assertThat(record.httpStatus()).isEqualTo(200);
			JsonNode summary = objectMapper.readTree(record.allowedResponse());
			assertThat(summary.get("httpStatus").asInt()).isEqualTo(200);
			assertThat(summary.get("bodyLength").asInt()).isEqualTo(unreadable.getBytes(StandardCharsets.UTF_8).length);
			assertThat(record.allowedResponse()).doesNotContain(PHONE_NUMBER);
		}

		@DisplayName("토스 문서가 승인되지 않았다고 밝힌 코드는 바로 실패이고 그 문구를 거절 사유로 담는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#declineCodes")
		void approve_whenDeclineCode_isDeclined(String code) {
			server.reply(Reply.of(403, errorBody(code, "결제 승인이 거절되었습니다.")));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.DECLINED);
			assertThat(result.reason()).isEqualTo("결제 승인이 거절되었습니다.");
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("바로 실패 목록은 토스 문서의 29개 코드다")
		@Test
		void declineCodes_areTheDocumentedTwentyNine() {
			assertThat(TossResponseClassifier.DECLINE_CODES).hasSize(29);
		}

		@DisplayName("이유 없는 거절은 판단할 수 없음이고 이유 없는 거절이라고 표시한다")
		@Test
		void approve_whenForbiddenRequest_isUndeterminedWithoutReason() {
			server.reply(Reply.of(403, errorBody("FORBIDDEN_REQUEST", "허용되지 않은 요청입니다.")));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST), true, true, null, false);
		}

		@DisplayName("결제 세션 상태와 우리 요청·키 오류는 판단할 수 없음이고 그 문구를 거절 사유로 쓰지 않는다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {"NOT_FOUND_PAYMENT", "NOT_FOUND_PAYMENT_SESSION", "ALREADY_PROCESSED_PAYMENT",
			"UNAUTHORIZED_KEY", "INVALID_API_KEY", "INVALID_REQUEST", "INVALID_REQUIRED_PARAM",
			"INVALID_IDEMPOTENCY_KEY"})
		void approve_whenSessionOrRequestError_isUndeterminedWithoutMessage(String code) {
			server.reply(Reply.of(400, errorBody(code, "문구")));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST), true, false, null, false);
		}

		@DisplayName("같은 멱등키의 첫 승인을 아직 처리 중이라는 409 답은 판단할 수 없음이고 그 문구를 거절 사유로 쓰지 않는다")
		@Test
		void approve_whenFirstRequestStillProcessing_isUndeterminedWithoutMessage() {
			server.reply(Reply.of(409, errorBody("IDEMPOTENT_REQUEST_PROCESSING", "이전 멱등 요청이 처리중입니다.")));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.BATCH), true, false, null, false);
		}

		@DisplayName("목록에 없는 4xx는 문서에 없는 코드까지 판단할 수 없음이고 그 문구를 담는다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {"PROVIDER_ERROR", "EXPIRED_PAYMENT", "SOMETHING_NEW_FROM_TOSS"})
		void approve_whenOtherClientError_isUndeterminedWithMessage(String code) {
			server.reply(Reply.of(400, errorBody(code, "결제 기한이 만료되었습니다.")));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST),
				true, false, "결제 기한이 만료되었습니다.", false);
		}

		@DisplayName("429와 5xx는 판단할 수 없음이고 서킷이 실패로 센다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(ints = {429, 500, 503})
		void approve_whenTooManyRequestsOrServerError_isGatewayFault(int status) {
			server.reply(Reply.of(status, errorBody("FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 오류")));

			assertUndetermined(adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST), true, false, null, true);
		}

		@DisplayName("연결하지 못하면 답을 못 받은 판단할 수 없음이고 서킷이 실패로 센다")
		@Test
		void approve_whenConnectionFails_isUnansweredGatewayFault() throws IOException {
			TossPaymentGatewayAdapter unreachable = adapterFor("http://127.0.0.1:" + closedPort());

			PgApproveResult result = unreachable.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertUndetermined(result, false, false, null, true);
			assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.CONNECT);
			assertThat(result.callRecord().allowedResponse()).isEqualTo("CONNECT_FAILURE");
		}

		@DisplayName("읽기 시간이 초과되면 답을 못 받은 판단할 수 없음이고 승인 요청은 한 번만 나간다")
		@Test
		void approve_whenReadTimesOut_isUnansweredAndSentOnce() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드"))
				.delayed(READ_TIMEOUT.toMillis() * 4));

			PgApproveResult result = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertUndetermined(result, false, false, null, true);
			assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.TIMEOUT);
			assertThat(result.callRecord().allowedResponse()).isEqualTo("READ_TIMEOUT");
			assertSentOnceFor(Duration.ofMillis(800), 1);
		}

		@DisplayName("배치의 승인은 회원 요청보다 짧은 읽기 제한 시간으로 끊는다")
		@Test
		void approve_whenBatch_usesShorterReadTimeout() {
			String done = paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드");
			long between = (BATCH_READ_TIMEOUT.toMillis() + READ_TIMEOUT.toMillis()) / 2;
			server.reply(Reply.of(200, done).delayed(between));
			server.reply(Reply.of(200, done).delayed(between));

			PgApproveResult member = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);
			PgApproveResult batch = adapter.approve(payment, AMOUNT, PgCallSource.BATCH);

			assertThat(member.outcome()).isEqualTo(PgApproveResult.Outcome.APPROVED);
			assertUndetermined(batch, false, false, null, true);
			assertThat(batch.callRecord().errorType()).isEqualTo(PgErrorType.TIMEOUT);
		}

		@DisplayName("keep-alive 연결이 요청을 받은 채 끊겨도 승인 요청을 다시 보내지 않는다")
		@Test
		void approve_whenKeepAliveConnectionDropsAfterRequest_doesNotResend() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));
			server.reply(Reply.drop());

			adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);
			PgApproveResult second = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			assertUndetermined(second, false, false, null, true);
			assertSentOnceFor(Duration.ofMillis(500), 2);
		}

		@DisplayName("앞 응답 뒤 연결이 닫혀도 다음 승인 요청은 많아야 한 번 닿는다")
		@Test
		void approve_whenConnectionClosedAfterPreviousReply_sendsNextAtMostOnce() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드"))
				.thenClose());
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));

			adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);
			PgApproveResult second = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);

			// 닫힌 연결을 다시 쓰다 실패하면 두 번째 요청은 토스에 닿지 않고, 새 연결로 보내면 한 번 닿는다.
			long expected = second.outcome() == PgApproveResult.Outcome.APPROVED ? 2 : 1;
			assertSentOnceFor(Duration.ofMillis(500), expected);
		}

		@DisplayName("호출 기록에는 허용한 필드만 남고 개인정보는 남지 않는다")
		@Test
		void approve_callRecordKeepsOnlyAllowedFields() throws Exception {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));

			PgCallRecord record = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST).callRecord();

			assertThat(record.errorType()).isEqualTo(PgErrorType.NONE);
			assertThat(record.resultCode()).isEqualTo("DONE");
			assertThat(record.httpStatus()).isEqualTo(200);
			JsonNode allowed = objectMapper.readTree(record.allowedResponse());
			assertThat(fieldNames(allowed)).isSubsetOf(Set.of("status", "orderId", "paymentKey", "totalAmount",
				"balanceAmount", "method", "lastTransactionKey", "approvedAt", "code", "message", "failure"));
			assertThat(fieldNames(allowed.get("failure"))).isSubsetOf(Set.of("code", "message"));
			assertThat(allowed.get("orderId").asText()).isEqualTo(PAYMENT_NUMBER);
			assertNoPersonalData(record.allowedResponse());
		}

		@DisplayName("오류 응답의 호출 기록에는 코드와 문구만 남는다")
		@Test
		void approve_errorCallRecordKeepsCodeAndMessage() throws Exception {
			server.reply(Reply.of(403, errorBody("REJECT_CARD_COMPANY", "결제 승인이 거절되었습니다.")));

			PgCallRecord record = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST).callRecord();

			assertThat(record.errorType()).isEqualTo(PgErrorType.HTTP);
			assertThat(record.resultCode()).isEqualTo("REJECT_CARD_COMPANY");
			assertThat(record.httpStatus()).isEqualTo(403);
			JsonNode allowed = objectMapper.readTree(record.allowedResponse());
			assertThat(fieldNames(allowed)).containsExactlyInAnyOrder("code", "message");
		}
	}

	@Nested
	@DisplayName("결제 키 조회")
	class Lookup {

		@DisplayName("결제 키를 경로에 싣고 시크릿 키를 Basic 인증으로 싣는다")
		@Test
		void lookup_sendsPaymentKeyAndBasicAuthorization() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")));

			adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			ReceivedRequest request = server.received().get(0);
			assertThat(request.method()).isEqualTo("GET");
			assertThat(request.path()).isEqualTo("/v1/payments/" + PG_PAYMENT_KEY);
			assertThat(request.headers()).containsEntry("authorization", "Basic " + FAKE_SECRET_BASE64);
		}

		@DisplayName("DONE은 승인이고 승인 뒤 취소됨이 아니다")
		@Test
		void lookup_whenDone_isApproved() {
			server.reply(Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "간편결제")));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.FOUND);
			assertThat(result.status()).isEqualTo(PgLookupResult.Status.APPROVED);
			assertThat(result.canceledAfterApproval()).isFalse();
			assertThat(result.payment().method()).isEqualTo(PgMethod.EASY_PAY);
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("int 상한을 넘는 금액의 DONE은 그 금액을 담은 승인이다")
		@Test
		void lookup_whenDoneWithAmountExceedingInt_isApprovedWithFullAmount() {
			server.reply(Reply.of(200,
				paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, LARGE_AMOUNT, LARGE_AMOUNT, "카드")));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.FOUND);
			assertThat(result.status()).isEqualTo(PgLookupResult.Status.APPROVED);
			assertThat(result.payment().amount()).isEqualTo(LARGE_AMOUNT);
		}

		@DisplayName("부분 취소된 결제의 승인 금액은 남은 금액이 아니라 처음 승인한 금액이고 승인 뒤 취소됨이다")
		@Test
		void lookup_whenPartialCanceled_usesTotalAmountAndMarksCanceled() {
			server.reply(Reply.of(200, paymentBody("PARTIAL_CANCELED", PAYMENT_NUMBER, PG_PAYMENT_KEY, 1_000, 700, "카드")));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.BATCH);

			assertThat(result.status()).isEqualTo(PgLookupResult.Status.APPROVED);
			assertThat(result.payment().amount()).isEqualTo(1_000);
			assertThat(result.canceledAfterApproval()).isTrue();
		}

		@DisplayName("전액 취소된 결제도 승인 뒤 취소됨이다")
		@Test
		void lookup_whenCanceled_isApprovedAndCanceled() {
			server.reply(Reply.of(200, paymentBody("CANCELED", PAYMENT_NUMBER, PG_PAYMENT_KEY, 1_000, 0, "카드")));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.BATCH);

			assertThat(result.status()).isEqualTo(PgLookupResult.Status.APPROVED);
			assertThat(result.payment().amount()).isEqualTo(1_000);
			assertThat(result.canceledAfterApproval()).isTrue();
		}

		@DisplayName("ABORTED·EXPIRED는 더는 승인될 수 없음이고 실패 문구를 옮긴다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {"ABORTED", "EXPIRED"})
		void lookup_whenAbortedOrExpired_isNotApprovable(String status) {
			server.reply(Reply.of(200, paymentBody(status, PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, null)));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.FOUND);
			assertThat(result.status()).isEqualTo(PgLookupResult.Status.NOT_APPROVABLE);
			assertThat(result.payment().paymentNumber()).isEqualTo(PAYMENT_NUMBER);
			assertThat(result.failureMessage()).isEqualTo("일시적인 오류가 발생했습니다.");
		}

		@DisplayName("IN_PROGRESS는 승인 전이고 결제 번호와 금액을 옮긴다")
		@Test
		void lookup_whenInProgress_isAwaitingApproval() {
			server.reply(Reply.of(200, paymentBody("IN_PROGRESS", PAYMENT_NUMBER, PG_PAYMENT_KEY, 900, 900, null)));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.BATCH);

			assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.FOUND);
			assertThat(result.status()).isEqualTo(PgLookupResult.Status.AWAITING_APPROVAL);
			assertThat(result.payment().paymentNumber()).isEqualTo(PAYMENT_NUMBER);
			assertThat(result.payment().amount()).isEqualTo(900);
		}

		@DisplayName("READY·WAITING_FOR_DEPOSIT은 승인 전이 아니라 끝나지 않음이고 결제 번호와 금액을 옮긴다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {"READY", "WAITING_FOR_DEPOSIT"})
		void lookup_whenNotFinished_isNotFinished(String status) {
			server.reply(Reply.of(200, paymentBody(status, PAYMENT_NUMBER, PG_PAYMENT_KEY, 900, 900, null)));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(result.status()).isEqualTo(PgLookupResult.Status.NOT_FINISHED);
			assertThat(result.payment().paymentNumber()).isEqualTo(PAYMENT_NUMBER);
			assertThat(result.payment().amount()).isEqualTo(900);
		}

		@DisplayName("결제 번호가 없는 답은 상태와 상관없이 답하지 않은 것으로 둔다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(strings = {"DONE", "ABORTED", "EXPIRED", "READY", "IN_PROGRESS"})
		void lookup_whenOrderIdMissing_isUnanswered(String status) {
			server.reply(Reply.of(200, paymentBody(status, null, PG_PAYMENT_KEY, AMOUNT, AMOUNT, null)));

			assertUnanswered(adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST), false);
		}

		@DisplayName("승인 금액이 0 이하이거나 결제 키가 빈 승인은 답하지 않은 것으로 둔다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#impossibleApprovals")
		void lookup_whenApprovalValuesImpossible_isUnanswered(String description, String body) {
			server.reply(Reply.of(200, body));

			assertUnanswered(adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST), false);
		}

		@DisplayName("404 NOT_FOUND_PAYMENT는 그런 결제 없음이다")
		@Test
		void lookup_whenNotFoundPayment_isNotFound() {
			server.reply(Reply.of(404, errorBody("NOT_FOUND_PAYMENT", "존재하지 않는 결제 정보 입니다.")));

			PgLookupResult result = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.NOT_FOUND);
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("그 밖의 4xx와 읽지 못한 200은 답하지 않은 것이고 서킷이 세지 않는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#lookupNonFaultReplies")
		void lookup_whenOtherReply_isUnansweredWithoutFault(String description, int status, String body) {
			server.reply(Reply.of(status, body));

			assertUnanswered(adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST), false);
		}

		@DisplayName("429와 5xx는 답하지 않은 것이고 서킷이 실패로 센다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(ints = {429, 500, 503})
		void lookup_whenTooManyRequestsOrServerError_isGatewayFault(int status) {
			server.reply(Reply.of(status, errorBody("FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 오류")));

			assertUnanswered(adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST), true);
		}

		@DisplayName("연결하지 못하면 답하지 않은 것이고 서킷이 실패로 센다")
		@Test
		void lookup_whenConnectionFails_isGatewayFault() throws IOException {
			TossPaymentGatewayAdapter unreachable = adapterFor("http://127.0.0.1:" + closedPort());

			assertUnanswered(unreachable.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST), true);
		}

		@DisplayName("배치는 회원 요청보다 짧은 읽기 제한 시간으로 끊는다")
		@Test
		void lookup_whenBatch_usesShorterReadTimeout() {
			String done = paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드");
			long between = (BATCH_READ_TIMEOUT.toMillis() + READ_TIMEOUT.toMillis()) / 2;
			server.reply(Reply.of(200, done).delayed(between));
			server.reply(Reply.of(200, done).delayed(between));

			PgLookupResult member = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);
			PgLookupResult batch = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.BATCH);

			assertThat(member.outcome()).isEqualTo(PgLookupResult.Outcome.FOUND);
			assertUnanswered(batch, true);
		}
	}

	@Nested
	@DisplayName("로그")
	class Logging {

		@DisplayName("승인과 조회의 어떤 답에도 로그에 시크릿 키·그 base64 값·개인정보가 남지 않는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterTest#loggedReplies")
		void anyReply_leavesNoSecretOrPersonalDataInLogs(String description, Reply reply) throws IOException {
			server.reply(reply);
			server.reply(reply);

			PgCallRecord record = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST).callRecord();
			adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertNoSecretInLogs();
			assertNoPersonalData(record.allowedResponse());
			assertThat(record.allowedResponse()).doesNotContain(FAKE_SECRET_KEY).doesNotContain(FAKE_SECRET_BASE64);
		}

		@DisplayName("연결하지 못해도 로그에 시크릿 키와 그 base64 값이 남지 않는다")
		@Test
		void connectionFailure_leavesNoSecretInLogs() throws IOException {
			TossPaymentGatewayAdapter unreachable = adapterFor("http://127.0.0.1:" + closedPort());

			unreachable.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST);
			unreachable.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(logs.list).isNotEmpty();
			assertNoSecretInLogs();
		}

		@DisplayName("읽기 시간이 초과돼도 로그에 시크릿 키와 그 base64 값이 남지 않는다")
		@Test
		void readTimeout_leavesNoSecretInLogs() {
			Reply slow = Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드"))
				.delayed(READ_TIMEOUT.toMillis() * 3);
			server.reply(slow);
			server.reply(slow);

			PgCallRecord record = adapter.approve(payment, AMOUNT, PgCallSource.MEMBER_REQUEST).callRecord();
			adapter.lookup(PG_PAYMENT_KEY, PgCallSource.MEMBER_REQUEST);

			assertThat(logs.list).isNotEmpty();
			assertNoSecretInLogs();
			assertThat(record.allowedResponse()).isEqualTo("READ_TIMEOUT");
		}
	}

	// ── 값 ───────────────────────────────────────────────────────

	static Stream<Arguments> methods() {
		return Stream.of(
			Arguments.of("카드", PgMethod.CARD),
			Arguments.of("간편결제", PgMethod.EASY_PAY),
			Arguments.of("계좌이체", PgMethod.OTHER),
			Arguments.of(null, PgMethod.OTHER)
		);
	}

	static Stream<Arguments> impossibleApprovals() {
		return Stream.of(
			Arguments.of("금액 0", paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, 0, 0, "카드")),
			Arguments.of("금액 음수", paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, -1, -1, "카드")),
			Arguments.of("금액 없음", paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, null, null, "카드")),
			Arguments.of("금액이 64비트 정수 밖", paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY,
				BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), null, "카드")),
			Arguments.of("금액이 정수 아님", paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, 1_000.5, null, "카드")),
			Arguments.of("결제 번호 없음", paymentBody("DONE", null, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")),
			Arguments.of("결제 번호 빈 값", paymentBody("DONE", " ", PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드")),
			Arguments.of("결제 키 없음", paymentBody("DONE", PAYMENT_NUMBER, null, AMOUNT, AMOUNT, "카드"))
		);
	}

	static Stream<String> declineCodes() {
		return TossResponseClassifier.DECLINE_CODES.stream().sorted();
	}

	static Stream<Arguments> lookupNonFaultReplies() {
		return Stream.of(
			Arguments.of("401 UNAUTHORIZED_KEY", 401, errorBody("UNAUTHORIZED_KEY", "인증되지 않은 키")),
			Arguments.of("404 다른 코드", 404, errorBody("NOT_FOUND_MERCHANT", "없음")),
			Arguments.of("400 본문 없음", 400, ""),
			Arguments.of("200 읽지 못한 본문", 200, "not-json"),
			Arguments.of("200 모르는 상태", 200,
				paymentBody("SOMETHING_NEW", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, null))
		);
	}

	static Stream<Arguments> loggedReplies() {
		return Stream.of(
			Arguments.of("정상 응답", Reply.of(200, paymentBody("DONE", PAYMENT_NUMBER, PG_PAYMENT_KEY, AMOUNT, AMOUNT, "카드"))),
			Arguments.of("해석할 수 없는 응답", Reply.of(200, "{\"mobilePhone\":\"" + PHONE_NUMBER + "\"")),
			Arguments.of("4xx", Reply.of(400, errorBodyWithPersonalData())),
			Arguments.of("5xx", Reply.of(500, errorBodyWithPersonalData()))
		);
	}

	/** 토스 결제 응답처럼 개인정보 필드를 함께 싣는다. 값이 null이면 그 필드를 뺀다 */
	static String paymentBody(String status, String orderId, String paymentKey, Number totalAmount,
		Number balanceAmount, String method) {
		StringBuilder body = new StringBuilder("{");
		appendField(body, "status", status);
		appendField(body, "orderId", orderId);
		appendField(body, "paymentKey", paymentKey);
		if (totalAmount != null) {
			body.append("\"totalAmount\":").append(totalAmount).append(',');
		}
		if (balanceAmount != null) {
			body.append("\"balanceAmount\":").append(balanceAmount).append(',');
		}
		appendField(body, "method", method);
		appendField(body, "lastTransactionKey", TRANSACTION_KEY);
		appendField(body, "approvedAt", "2026-12-03T10:00:00+09:00");
		body.append("\"failure\":{\"code\":\"PROVIDER_ERROR\",\"message\":\"일시적인 오류가 발생했습니다.\",")
			.append("\"detail\":\"").append(ACCOUNT_HOLDER).append("\"},");
		body.append("\"easyPay\":{\"provider\":\"토스페이\"},");
		body.append("\"mobilePhone\":\"").append(PHONE_NUMBER).append("\",");
		body.append("\"virtualAccount\":{\"accountNumber\":\"").append(ACCOUNT_NUMBER)
			.append("\",\"customerName\":\"").append(ACCOUNT_HOLDER).append("\"},");
		body.append("\"receipt\":{\"url\":\"").append(RECEIPT_URL).append("\"}");
		return body.append('}').toString();
	}

	static String errorBody(String code, String message) {
		return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}";
	}

	private static String errorBodyWithPersonalData() {
		return "{\"code\":\"PROVIDER_ERROR\",\"message\":\"오류\",\"mobilePhone\":\"" + PHONE_NUMBER
			+ "\",\"accountNumber\":\"" + ACCOUNT_NUMBER + "\"}";
	}

	private static void appendField(StringBuilder body, String name, String value) {
		if (value != null) {
			body.append('"').append(name).append("\":\"").append(value).append("\",");
		}
	}

	// ── 확인 ─────────────────────────────────────────────────────

	private TossPaymentGatewayAdapter adapterFor(String baseUrl) {
		TossProperties properties = new TossProperties(FAKE_SECRET_KEY, baseUrl,
			new TossProperties.Timeout(CONNECT_TIMEOUT, READ_TIMEOUT, BATCH_READ_TIMEOUT, REFUND_BATCH_READ_TIMEOUT));
		return new TossPaymentGatewayAdapter(new TossClient(properties), objectMapper);
	}

	private static int closedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		}
	}

	private static void assertUndetermined(PgApproveResult result, boolean answered, boolean withoutReason,
		String reason, boolean gatewayFault) {
		assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.UNDETERMINED);
		assertThat(result.payment()).isNull();
		assertThat(result.answered()).isEqualTo(answered);
		assertThat(result.declinedWithoutReason()).isEqualTo(withoutReason);
		assertThat(result.reason()).isEqualTo(reason);
		assertThat(result.gatewayFault()).isEqualTo(gatewayFault);
	}

	private static void assertUnanswered(PgLookupResult result, boolean gatewayFault) {
		assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.UNANSWERED);
		assertThat(result.gatewayFault()).isEqualTo(gatewayFault);
	}

	/** 흉내 서버가 받은 승인 요청 수가 한동안 기대한 값에서 늘지 않는지 본다 */
	private void assertSentOnceFor(Duration duration, long expected) {
		await().during(duration).atMost(duration.plusSeconds(2))
			.until(() -> server.receivedCount("POST", CONFIRM_PATH) == expected);
	}

	private void assertNoSecretInLogs() {
		List<String> texts = new ArrayList<>();
		for (ILoggingEvent event : logs.list) {
			texts.add(event.getFormattedMessage());
			texts.addAll(event.getMDCPropertyMap().values());
			for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
				texts.add(proxy.getMessage());
				for (StackTraceElementProxy element : proxy.getStackTraceElementProxyArray()) {
					texts.add(element.getSTEAsString());
				}
			}
		}
		assertThat(texts).allSatisfy(text -> {
			if (text != null) {
				assertThat(text).doesNotContain(FAKE_SECRET_KEY).doesNotContain(FAKE_SECRET_BASE64);
				assertNoPersonalData(text);
			}
		});
	}

	private static void assertNoPersonalData(String text) {
		assertThat(text)
			.doesNotContain(PHONE_NUMBER)
			.doesNotContain(ACCOUNT_NUMBER)
			.doesNotContain(ACCOUNT_HOLDER)
			.doesNotContain(RECEIPT_URL);
	}

	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		Iterator<String> iterator = node.fieldNames();
		iterator.forEachRemaining(names::add);
		return names;
	}
}
