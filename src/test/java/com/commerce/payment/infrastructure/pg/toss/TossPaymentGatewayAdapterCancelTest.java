package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.infrastructure.pg.toss.FakeTossServer.ReceivedRequest;
import com.commerce.payment.infrastructure.pg.toss.FakeTossServer.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 토스 응답을 흉내 낸 HTTP 서버로 어댑터의 환불 취소와 환불 취소 조회를 불러, 요청 모양과 답을 어느 뜻으로 나누는지,
 * 취소 내역에서 이 환불의 결제사 취소만 가르는지, 호출 기록과 로그에 허용하지 않은 값이 남지 않는지 본다.
 */
@DisplayName("토스 어댑터 환불 취소")
class TossPaymentGatewayAdapterCancelTest {

	private static final String CANCEL_PATH_FORMAT = "/v1/payments/%s/cancel";
	private static final String LOOKUP_PATH_FORMAT = "/v1/payments/%s";
	private static final String ERROR_CODES_RESOURCE = "/pg/toss/toss-error-codes.md";

	/** 형식만 흉내 낸 가짜 키 */
	private static final String FAKE_SECRET_KEY = "test_sk_FakeSecretForCancelTest01";
	private static final String FAKE_SECRET_BASE64 =
		Base64.getEncoder().encodeToString((FAKE_SECRET_KEY + ":").getBytes(StandardCharsets.UTF_8));

	private static final String PG_PAYMENT_KEY = "tgen_20261211canceltest";
	private static final String REFUND_KEY = "RF-" + "0".repeat(31) + "1";
	private static final String OTHER_REFUND_KEY = "RF-" + "0".repeat(31) + "2";
	private static final String PG_IDEMPOTENCY_KEY = REFUND_KEY + "-0";
	private static final long TOTAL_AMOUNT = 1_000;
	private static final long REFUND_AMOUNT = 300;
	private static final String CANCELED_AT = "2026-12-11T10:00:00+09:00";

	private static final String PHONE_NUMBER = "01099998888";
	private static final String CARD_NUMBER = "43301234****123*";

	private static final Duration CONNECT_TIMEOUT = Duration.ofMillis(500);
	private static final Duration READ_TIMEOUT = Duration.ofMillis(400);
	private static final Duration BATCH_READ_TIMEOUT = Duration.ofMillis(150);
	private static final Duration REFUND_BATCH_READ_TIMEOUT = Duration.ofMillis(1_200);

	private static final Pattern ERROR_CODE_ROW = Pattern.compile("^\\| (\\d{3}) \\| `([A-Z_]+)` \\|", Pattern.MULTILINE);

	private final ObjectMapper objectMapper = new ObjectMapper();

	private FakeTossServer server;
	private TossPaymentGatewayAdapter adapter;

	private Logger rootLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		server = new FakeTossServer();
		adapter = adapterFor(server.baseUrl());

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
	@DisplayName("취소 요청")
	class Request {

		@DisplayName("멱등키는 토스 멱등 키, 사유는 [토스 멱등 키] 환불 사유, 금액은 환불 금액이고 잔액 확인 값이 없으면 싣지 않는다")
		@ParameterizedTest(name = "환불 금액 {0}")
		@ValueSource(longs = {REFUND_AMOUNT, TOTAL_AMOUNT})
		void cancel_sendsIdempotencyKeyReasonAndAmountWithoutRefundableAmount(long amount) throws Exception {
			String pgIdempotencyKey = REFUND_KEY + "-3";
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - amount, cancel(pgIdempotencyKey, "DONE", amount))));

			adapter.cancel(request(pgIdempotencyKey, amount), PgCallSource.MEMBER_REQUEST);

			ReceivedRequest received = server.received().get(0);
			assertThat(received.method()).isEqualTo("POST");
			assertThat(received.path()).isEqualTo(CANCEL_PATH_FORMAT.formatted(PG_PAYMENT_KEY));
			assertThat(received.headers()).containsEntry("idempotency-key", pgIdempotencyKey);
			assertThat(received.headers()).containsEntry("authorization", "Basic " + FAKE_SECRET_BASE64);
			assertThat(received.headers()).containsKey("content-length");
			JsonNode body = objectMapper.readTree(received.body());
			assertThat(body.get("cancelReason").asText()).isEqualTo("[" + pgIdempotencyKey + "] ORDER_CANCELED");
			assertThat(body.get("cancelAmount").asLong()).isEqualTo(amount);
			assertThat(body.has("refundableAmount")).isFalse();
		}

		@DisplayName("잔액 확인 값이 있으면 refundableAmount로 싣는다")
		@ParameterizedTest(name = "잔액 확인 값 {0}")
		@ValueSource(longs = {TOTAL_AMOUNT, REFUND_AMOUNT})
		void cancel_whenRefundableAmountGiven_sendsIt(long refundableAmount) throws Exception {
			server.reply(Reply.of(200, cancelBody(refundableAmount - REFUND_AMOUNT,
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT))));

			adapter.cancel(new PgCancelRequest(PG_PAYMENT_KEY, REFUND_KEY, PG_IDEMPOTENCY_KEY,
				RefundReason.ORDER_CANCELED, REFUND_AMOUNT, refundableAmount), PgCallSource.MEMBER_REQUEST);

			JsonNode body = objectMapper.readTree(server.received().get(0).body());
			assertThat(body.get("refundableAmount").isIntegralNumber()).isTrue();
			assertThat(body.get("refundableAmount").asLong()).isEqualTo(refundableAmount);
			assertThat(body.get("cancelAmount").asLong()).isEqualTo(REFUND_AMOUNT);
			assertThat(body.get("cancelReason").asText()).isEqualTo("[" + PG_IDEMPOTENCY_KEY + "] ORDER_CANCELED");
		}

		@DisplayName("환불 키에서 파생하지 않은 토스 멱등 키로는 요청을 만들 수 없다")
		@Test
		void request_whenIdempotencyKeyNotDerivedFromRefundKey_isRejected() {
			assertThatThrownBy(() -> new PgCancelRequest(
					PG_PAYMENT_KEY, REFUND_KEY, OTHER_REFUND_KEY + "-0", RefundReason.ORDER_CANCELED, REFUND_AMOUNT, null))
				.isInstanceOf(IllegalArgumentException.class);
		}

		@DisplayName("회원 요청과 운영자 요청은 회원 요청의 읽기 제한 시간으로, 환불 배치는 더 긴 환불 배치의 읽기 제한 시간으로 끊는다")
		@Test
		void cancel_whenBatch_waitsLongerThanMemberAndAdminRequest() {
			String done = cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT, cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT));
			long between = (READ_TIMEOUT.toMillis() + REFUND_BATCH_READ_TIMEOUT.toMillis()) / 2;
			server.reply(Reply.of(200, done).delayed(between));
			server.reply(Reply.of(200, done).delayed(between));
			server.reply(Reply.of(200, done).delayed(between));

			PgCancelResult member = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);
			PgCancelResult admin = adapter.cancel(request(), PgCallSource.ADMIN_REQUEST);
			PgCancelResult batch = adapter.cancel(request(), PgCallSource.BATCH);

			assertPending(member, RefundPendingAnswer.NO_ANSWER);
			assertPending(admin, RefundPendingAnswer.NO_ANSWER);
			assertThat(batch.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		}

		@DisplayName("읽기 시간이 초과돼도 취소 요청은 한 번만 나간다")
		@Test
		void cancel_whenReadTimesOut_isSentOnce() {
			server.reply(Reply.of(200, cancelBody(0, cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT)))
				.delayed(READ_TIMEOUT.toMillis() * 4));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.NO_ANSWER);
			assertThat(result.gatewayFault()).isTrue();
			assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.TIMEOUT);
			String path = CANCEL_PATH_FORMAT.formatted(PG_PAYMENT_KEY);
			await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(3))
				.until(() -> server.receivedCount("POST", path) == 1);
		}
	}

	@Nested
	@DisplayName("취소 답")
	class Answer {

		@DisplayName("200이고 이 환불의 결제사 취소가 있으면 성립이고 그 항목의 값을 옮긴다")
		@Test
		void cancel_whenOwnDoneCancelPresent_succeeds() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT,
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT, "tx-own", CANCELED_AT))));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
			assertThat(result.answer().cancels()).containsExactly(new PgRefundCancel(
				REFUND_KEY, true, REFUND_AMOUNT, "tx-own", OffsetDateTime.parse(CANCELED_AT)));
			assertThat(result.pgCode()).isNull();
			assertThat(result.pgMessage()).isNull();
			assertThat(result.authFailure()).isFalse();
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("앞 시도의 토스 멱등 키로 성립한 취소도 이 환불의 결제사 취소다")
		@Test
		void cancel_whenEarlierAttemptCancelPresent_succeeds() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT,
				cancel(REFUND_KEY + "-0", "DONE", REFUND_AMOUNT, "tx-first", CANCELED_AT))));

			PgCancelResult result = adapter.cancel(request(REFUND_KEY + "-1", REFUND_AMOUNT), PgCallSource.BATCH);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
			assertThat(result.answer().cancels()).extracting(PgRefundCancel::transactionKey).containsExactly("tx-first");
		}

		@DisplayName("이 환불의 결제사 취소가 둘이면 둘 다 넘긴다")
		@Test
		void cancel_whenOwnCancelTwice_passesBoth() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT * 2,
				cancel(REFUND_KEY + "-0", "DONE", REFUND_AMOUNT, "tx-first", CANCELED_AT),
				cancel(REFUND_KEY + "-1", "DONE", REFUND_AMOUNT, "tx-second", "2026-12-11T10:01:00+09:00"))));

			PgCancelResult result = adapter.cancel(request(REFUND_KEY + "-1", REFUND_AMOUNT), PgCallSource.BATCH);

			assertThat(result.answer().cancels()).extracting(PgRefundCancel::transactionKey)
				.containsExactly("tx-first", "tx-second");
		}

		@DisplayName("200이고 이 환불의 표시가 붙은 DONE 취소의 금액이 다르면 금액이 다름이다")
		@Test
		void cancel_whenOwnDoneCancelHasOtherAmount_isAmountMismatch() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - 500, cancel(PG_IDEMPOTENCY_KEY, "DONE", 500))));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.AMOUNT_MISMATCH);
			assertThat(result.answer().cancels()).isEmpty();
		}

		@DisplayName("200인데 이 환불의 표시가 붙은 취소가 없거나 DONE이 아니면 판단할 수 없음이고 답이 어긋났다고 남긴다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#mismatchedOkBodies")
		void cancel_whenOkWithoutOwnDoneCancel_isAnswerMismatch(String description, String body) {
			server.reply(Reply.of(200, body));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.ANSWER_MISMATCH);
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("200 본문을 읽지 못하면 답을 받지 못한 것이다")
		@Test
		void cancel_whenOkBodyUnreadable_isNoAnswer() {
			server.reply(Reply.of(200, "<html>" + PHONE_NUMBER + "</html>"));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.NO_ANSWER);
			assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.PARSE);
			assertThat(result.callRecord().allowedResponse()).doesNotContain(PHONE_NUMBER);
		}

		@DisplayName("연결하지 못하면 답을 받지 못한 것이고 서킷이 실패로 센다")
		@Test
		void cancel_whenConnectionFails_isNoAnswerAndGatewayFault() throws IOException {
			TossPaymentGatewayAdapter unreachable = adapterFor("http://127.0.0.1:" + closedPort());

			PgCancelResult result = unreachable.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.NO_ANSWER);
			assertThat(result.gatewayFault()).isTrue();
			assertThat(result.callRecord().errorType()).isEqualTo(PgErrorType.CONNECT);
			assertThat(result.callRecord().allowedResponse()).isEqualTo("CONNECT_FAILURE");
		}

		@DisplayName("토스 오류 코드가 없는 답은 답을 받지 못한 것이고 429·5xx만 서킷이 실패로 센다")
		@ParameterizedTest(name = "{0} 본문 \"{1}\"")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#codelessReplies")
		void cancel_whenNoTossCode_isNoAnswer(int status, String body, boolean gatewayFault) {
			server.reply(Reply.of(status, body));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.NO_ANSWER);
			assertThat(result.pgCode()).isNull();
			assertThat(result.gatewayFault()).isEqualTo(gatewayFault);
		}

		@DisplayName("409 IDEMPOTENT_REQUEST_PROCESSING은 앞 요청이 처리 중이라는 판단할 수 없음이다")
		@Test
		void cancel_whenIdempotentRequestProcessing_isInFlight() {
			server.reply(Reply.of(409, errorBody("IDEMPOTENT_REQUEST_PROCESSING", "이전 멱등 요청이 처리 중입니다.")));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.IN_FLIGHT);
			assertThat(result.pgCode()).isEqualTo("IDEMPOTENT_REQUEST_PROCESSING");
		}

		@DisplayName("취소 기한 지남·부분취소 불가·환불 불가 상점·결제사 환불 거절은 취소될 수 없음이고 그 까닭을 싣는다")
		@ParameterizedTest(name = "{0} {1} → {2}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#notCancelableCodes")
		void cancel_whenNotCancelableCode_isNotCancelable(int status, String code, RefundReviewCode reviewCode) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.NOT_CANCELABLE);
			assertThat(result.answer().reviewCode()).isEqualTo(reviewCode);
			assertThat(result.pgCode()).isEqualTo(code);
			assertThat(result.pgMessage()).isEqualTo("문구");
		}

		@DisplayName("오류 응답에 문구가 없으면 결제사 문구는 비어 있다")
		@Test
		void cancel_whenErrorWithoutMessage_hasNoMessage() {
			server.reply(Reply.of(400, "{\"code\":\"REFUND_REJECTED\"}"));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.NOT_CANCELABLE);
			assertThat(result.pgMessage()).isNull();
		}

		@DisplayName("이미 취소됐다거나 남은 금액이 모자란다는 코드는 판단할 수 없음이고 이미 취소됐다고 답했다고 남긴다")
		@ParameterizedTest(name = "{0} {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#claimedCanceledCodes")
		void cancel_whenClaimedCanceledCode_isClaimedCanceled(int status, String code) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			assertPending(adapter.cancel(request(), PgCallSource.MEMBER_REQUEST), RefundPendingAnswer.CLAIMED_CANCELED);
		}

		@DisplayName("토스 문서에 없는 코드는 처리했는지 모르는 답이라 같은 키 쪽이고 에러 로그를 남긴다")
		@ParameterizedTest(name = "{0} {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#undocumentedCodes")
		void cancel_whenUndocumentedCode_isNoAnswerAndLoggedAsError(int status, String code, boolean gatewayFault) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.NO_ANSWER);
			assertThat(result.pgCode()).isEqualTo(code);
			assertThat(result.gatewayFault()).isEqualTo(gatewayFault);
			assertThat(logs.list).anySatisfy(event -> {
				assertThat(event.getLevel()).isEqualTo(Level.ERROR);
				assertThat(event.getFormattedMessage()).contains(code);
			});
		}

		@DisplayName("문서에 있고 앞 규칙에 걸리지 않는 코드는 처리하지 않았다는 답이라 새 키 쪽이다")
		@ParameterizedTest(name = "{0} {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#rejectedCodes")
		void cancel_whenOtherDocumentedCode_isRejected(int status, String code, boolean gatewayFault) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			PgCancelResult result = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);

			assertPending(result, RefundPendingAnswer.REJECTED);
			assertThat(result.pgCode()).isEqualTo(code);
			assertThat(result.gatewayFault()).isEqualTo(gatewayFault);
		}

		@DisplayName("401 UNAUTHORIZED_KEY와 400 INVALID_API_KEY는 인증 실패로 표시하고 그 밖은 표시하지 않는다")
		@ParameterizedTest(name = "{0} {1} → {2}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#authFailureReplies")
		void cancel_marksAuthFailureOnlyForAuthCodes(int status, String code, boolean authFailure) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			assertThat(adapter.cancel(request(), PgCallSource.MEMBER_REQUEST).authFailure()).isEqualTo(authFailure);
		}

		@DisplayName("전체 에러 목록의 어느 코드도 답을 받지 못한 것으로 가지 않고 표의 뜻으로 간다")
		@ParameterizedTest(name = "{0} {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#documentedCodes")
		void cancel_whenAnyDocumentedCode_neverGoesToNoAnswer(int status, String code) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			PgCancelAnswer answer = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST).answer();

			assertThat(answer.pendingAnswer()).isNotEqualTo(RefundPendingAnswer.NO_ANSWER);
			assertThat(answer).isEqualTo(expectedMeaning(code));
		}

		@DisplayName("어댑터가 둔 문서 코드 목록은 '전체 에러 목록' 사본의 143개와 같다")
		@Test
		void documentedCodes_matchErrorCodeListCopy() throws IOException {
			Map<String, Integer> codes = documentedCodeRows();

			assertThat(codes).hasSize(143);
			assertThat(TossDocumentedErrorCodes.ALL).containsExactlyInAnyOrderElementsOf(codes.keySet());
		}
	}

	@Nested
	@DisplayName("이 환불의 결제사 취소 가르기")
	class Identify {

		@DisplayName("다른 환불의 표시, 표시 없음, DONE이 아님, 다른 금액인 항목은 빼고 모두 만족하는 항목만 넘긴다")
		@Test
		void cancel_passesOnlyEntriesSatisfyingAllConditions() {
			server.reply(Reply.of(200, cancelBody(0,
				cancel(OTHER_REFUND_KEY + "-0", "DONE", REFUND_AMOUNT, "tx-other-refund", CANCELED_AT),
				cancelWithReason("구매자 요청으로 직접 취소", "DONE", REFUND_AMOUNT, "tx-manual"),
				cancel(REFUND_KEY + "-0", "IN_PROGRESS", REFUND_AMOUNT, "tx-not-done", CANCELED_AT),
				cancel(REFUND_KEY + "-1", "DONE", 100, "tx-other-amount", CANCELED_AT),
				cancel(REFUND_KEY + "-2", "DONE", REFUND_AMOUNT, "tx-own", CANCELED_AT))));

			PgCancelResult result = adapter.cancel(request(REFUND_KEY + "-2", REFUND_AMOUNT), PgCallSource.BATCH);

			assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
			assertThat(result.answer().cancels()).extracting(PgRefundCancel::transactionKey).containsExactly("tx-own");
		}

		@DisplayName("조회에서도 다른 환불의 표시, 표시 없음, DONE이 아님, 다른 금액인 항목은 이 환불의 결제사 취소가 아니다")
		@Test
		void findRefundCancel_passesOnlyEntriesSatisfyingAllConditions() {
			server.reply(Reply.of(200, cancelBody(0,
				cancel(OTHER_REFUND_KEY + "-0", "DONE", REFUND_AMOUNT, "tx-other-refund", CANCELED_AT),
				cancelWithReason("구매자 요청으로 직접 취소", "DONE", REFUND_AMOUNT, "tx-manual"),
				cancel(REFUND_KEY + "-0", "DONE", REFUND_AMOUNT, "tx-own", CANCELED_AT))));

			PgRefundLookup lookup = findRefundCancel().lookup();

			assertThat(lookup.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
			assertThat(lookup.cancels()).extracting(PgRefundCancel::transactionKey).containsExactly("tx-own");
		}

		@DisplayName("다른 환불의 표시만 있으면 이 환불의 취소가 없다")
		@Test
		void findRefundCancel_whenOnlyOtherRefundMarked_isNone() {
			server.reply(Reply.of(200, cancelBody(700, cancel(OTHER_REFUND_KEY + "-0", "DONE", REFUND_AMOUNT))));

			assertThat(findRefundCancel().lookup()).isEqualTo(PgRefundLookup.none(700));
		}
	}

	@Nested
	@DisplayName("서버가 보내지 않은 취소 가르기")
	class ForeignCancel {

		@DisplayName("취소 내역이 모두 서버가 보낸 취소면 끝났는지와 관계없이 서버가 보내지 않은 취소가 없다")
		@Test
		void findRefundCancel_whenAllCancelsSentByServer_hasNoForeignCancel() {
			server.reply(Reply.of(200, cancelBody(400,
				cancel(OTHER_REFUND_KEY + "-0", "DONE", REFUND_AMOUNT),
				cancel(OTHER_REFUND_KEY + "-1", "IN_PROGRESS", 200),
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT))));

			PgRefundLookup lookup = findRefundCancel().lookup();

			assertThat(lookup.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
			assertThat(lookup.foreignCancelExists()).isFalse();
		}

		@DisplayName("사유가 없거나 [RF-로 시작하지 않는 취소가 상태와 관계없이 하나라도 있으면 서버가 보내지 않은 취소가 있다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#foreignCancels")
		void findRefundCancel_whenAnyCancelNotSentByServer_hasForeignCancel(String description, String foreignCancel) {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT,
				cancel(OTHER_REFUND_KEY + "-0", "DONE", 100), foreignCancel)));

			assertThat(findRefundCancel().lookup()).isEqualTo(
				PgRefundLookup.none(TOTAL_AMOUNT - REFUND_AMOUNT).withForeignCancelExists(true));
		}

		@DisplayName("이 환불의 결제사 취소가 있어도 서버가 보내지 않은 취소가 있으면 함께 싣는다")
		@Test
		void findRefundCancel_whenFoundWithManualCancel_carriesBoth() {
			server.reply(Reply.of(200, cancelBody(200,
				cancelWithReason("구매자 요청으로 직접 취소", "DONE", 500, "tx-manual"),
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT, "tx-own", CANCELED_AT))));

			PgRefundLookup lookup = findRefundCancel().lookup();

			assertThat(lookup.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
			assertThat(lookup.cancels()).extracting(PgRefundCancel::transactionKey).containsExactly("tx-own");
			assertThat(lookup.foreignCancelExists()).isTrue();
		}

		@DisplayName("상점관리자에서 전액 취소한 결제는 이 환불의 취소가 없고 서버가 보내지 않은 취소가 있다")
		@Test
		void findRefundCancel_whenWhollyCanceledByMerchant_isNoneWithForeignCancel() {
			server.reply(Reply.of(200, cancelBody(0,
				cancelWithReason("구매자 요청으로 직접 취소", "DONE", TOTAL_AMOUNT, "tx-manual"))));

			assertThat(findRefundCancel().lookup()).isEqualTo(PgRefundLookup.none(0).withForeignCancelExists(true));
		}

		@DisplayName("답을 받지 못한 조회에는 서버가 보내지 않은 취소가 있다고 싣지 않는다")
		@Test
		void findRefundCancel_whenUnanswered_hasNoForeignCancel() {
			server.reply(Reply.of(404, errorBody("NOT_FOUND_PAYMENT", "존재하지 않는 결제 정보 입니다.")));

			assertThat(findRefundCancel().lookup().foreignCancelExists()).isFalse();
		}
	}

	@Nested
	@DisplayName("환불 취소 조회")
	class Lookup {

		@DisplayName("결제 키를 경로에 싣고 시크릿 키를 Basic 인증으로 싣는다")
		@Test
		void findRefundCancel_sendsPaymentKeyAndBasicAuthorization() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT)));

			findRefundCancel();

			ReceivedRequest received = server.received().get(0);
			assertThat(received.method()).isEqualTo("GET");
			assertThat(received.path()).isEqualTo(LOOKUP_PATH_FORMAT.formatted(PG_PAYMENT_KEY));
			assertThat(received.headers()).containsEntry("authorization", "Basic " + FAKE_SECRET_BASE64);
		}

		@DisplayName("표시가 붙은 DONE 취소의 금액이 다르면 금액이 다름이고 잔액을 싣는다")
		@Test
		void findRefundCancel_whenOwnDoneCancelHasOtherAmount_isAmountMismatch() {
			server.reply(Reply.of(200, cancelBody(500, cancel(PG_IDEMPOTENCY_KEY, "DONE", 500))));

			assertThat(findRefundCancel().lookup()).isEqualTo(PgRefundLookup.amountMismatch(500L));
		}

		@DisplayName("표시가 붙은 취소가 DONE이 아니면 끝나지 않음이다")
		@Test
		void findRefundCancel_whenOwnCancelNotDone_isNotDone() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT, cancel(PG_IDEMPOTENCY_KEY, "IN_PROGRESS", REFUND_AMOUNT))));

			assertThat(findRefundCancel().lookup()).isEqualTo(PgRefundLookup.notDone(TOTAL_AMOUNT));
		}

		@DisplayName("취소 내역이 비었으면 이 환불의 취소가 없고 잔액을 싣는다")
		@Test
		void findRefundCancel_whenNoCancels_isNoneWithBalance() {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT)));

			PgRefundLookupResult result = findRefundCancel();

			assertThat(result.lookup()).isEqualTo(PgRefundLookup.none(TOTAL_AMOUNT));
			assertThat(result.gatewayFault()).isFalse();
			assertThat(result.authFailure()).isFalse();
		}

		@DisplayName("이 환불의 취소가 없는데 잔액을 읽지 못하면 아무것도 정하지 않는 답이다")
		@Test
		void findRefundCancel_whenNoneWithoutBalance_isUnanswered() {
			server.reply(Reply.of(200, "{\"status\":\"DONE\",\"cancels\":null}"));

			assertThat(findRefundCancel().lookup()).isEqualTo(PgRefundLookup.unanswered());
		}

		@DisplayName("결제를 못 찾았거나 읽지 못한 답은 아무것도 정하지 않고 토스 코드를 싣는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#unansweredLookupReplies")
		void findRefundCancel_whenNotFoundOrUnreadable_isUnanswered(String description, int status, String body,
			String pgCode) {
			server.reply(Reply.of(status, body));

			PgRefundLookupResult result = findRefundCancel();

			assertThat(result.lookup()).isEqualTo(PgRefundLookup.unanswered());
			assertThat(result.pgCode()).isEqualTo(pgCode);
			assertThat(result.gatewayFault()).isFalse();
		}

		@DisplayName("인증 실패는 아무것도 정하지 않고 인증 실패로 표시한다")
		@ParameterizedTest(name = "{0} {1}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#authFailureCodes")
		void findRefundCancel_whenAuthFailure_isUnansweredAndMarked(int status, String code) {
			server.reply(Reply.of(status, errorBody(code, "문구")));

			PgRefundLookupResult result = findRefundCancel();

			assertThat(result.lookup()).isEqualTo(PgRefundLookup.unanswered());
			assertThat(result.authFailure()).isTrue();
			assertThat(result.pgCode()).isEqualTo(code);
		}

		@DisplayName("429와 5xx는 아무것도 정하지 않고 서킷이 실패로 센다")
		@ParameterizedTest(name = "{0}")
		@ValueSource(ints = {429, 500, 502})
		void findRefundCancel_whenTooManyRequestsOrServerError_isGatewayFault(int status) {
			server.reply(Reply.of(status, ""));

			PgRefundLookupResult result = findRefundCancel();

			assertThat(result.lookup()).isEqualTo(PgRefundLookup.unanswered());
			assertThat(result.gatewayFault()).isTrue();
		}

		@DisplayName("연결하지 못하면 아무것도 정하지 않고 서킷이 실패로 센다")
		@Test
		void findRefundCancel_whenConnectionFails_isGatewayFault() throws IOException {
			TossPaymentGatewayAdapter unreachable = adapterFor("http://127.0.0.1:" + closedPort());

			PgRefundLookupResult result =
				unreachable.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, REFUND_AMOUNT, PgCallSource.BATCH);

			assertThat(result.lookup()).isEqualTo(PgRefundLookup.unanswered());
			assertThat(result.gatewayFault()).isTrue();
		}

		@DisplayName("환불 배치의 조회는 결제 대사의 조회보다 긴 읽기 제한 시간으로 끊는다")
		@Test
		void findRefundCancel_whenBatch_waitsLongerThanPaymentReconcile() {
			String body = cancelBody(TOTAL_AMOUNT);
			long between = (READ_TIMEOUT.toMillis() + REFUND_BATCH_READ_TIMEOUT.toMillis()) / 2;
			server.reply(Reply.of(200, body).delayed(between));
			server.reply(Reply.of(200, body).delayed(between));

			PgLookupResult paymentReconcile = adapter.lookup(PG_PAYMENT_KEY, PgCallSource.BATCH);
			PgRefundLookupResult refundBatch = findRefundCancel();

			assertThat(paymentReconcile.outcome()).isEqualTo(PgLookupResult.Outcome.UNANSWERED);
			assertThat(refundBatch.lookup()).isEqualTo(PgRefundLookup.none(TOTAL_AMOUNT));
		}
	}

	@Nested
	@DisplayName("호출 기록과 로그")
	class Records {

		@DisplayName("취소 응답의 호출 기록에는 허용한 필드와 취소 내역의 허용 필드만 남는다")
		@Test
		void cancel_callRecordKeepsOnlyAllowedFields() throws Exception {
			server.reply(Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT,
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT, "tx-own", CANCELED_AT))));

			PgCallRecord record = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST).callRecord();

			assertThat(record.errorType()).isEqualTo(PgErrorType.NONE);
			assertThat(record.resultCode()).isEqualTo("PARTIAL_CANCELED");
			assertThat(record.httpStatus()).isEqualTo(200);
			JsonNode allowed = objectMapper.readTree(record.allowedResponse());
			assertThat(fieldNames(allowed)).isSubsetOf(Set.of("status", "orderId", "paymentKey", "totalAmount",
				"balanceAmount", "method", "lastTransactionKey", "approvedAt", "code", "message", "failure", "cancels"));
			JsonNode cancel = allowed.get("cancels").get(0);
			assertThat(fieldNames(cancel)).containsExactlyInAnyOrder(
				"transactionKey", "cancelAmount", "cancelStatus", "canceledAt", "cancelReason");
			assertThat(cancel.get("cancelReason").asText()).isEqualTo("[" + PG_IDEMPOTENCY_KEY + "] ORDER_CANCELED");
			assertThat(record.allowedResponse()).doesNotContain(PHONE_NUMBER).doesNotContain(CARD_NUMBER);
		}

		@DisplayName("오류 응답의 호출 기록에는 코드와 문구만 남는다")
		@Test
		void cancel_errorCallRecordKeepsCodeAndMessage() throws Exception {
			server.reply(Reply.of(403, errorBody("EXCEED_MAX_REFUND_DUE", "환불 가능한 기간이 초과했습니다.")));

			PgCallRecord record = adapter.cancel(request(), PgCallSource.MEMBER_REQUEST).callRecord();

			assertThat(record.errorType()).isEqualTo(PgErrorType.HTTP);
			assertThat(record.resultCode()).isEqualTo("EXCEED_MAX_REFUND_DUE");
			assertThat(fieldNames(objectMapper.readTree(record.allowedResponse())))
				.containsExactlyInAnyOrder("code", "message");
		}

		@DisplayName("취소와 조회의 어떤 답에도 로그에 시크릿 키·그 base64 값·개인정보가 남지 않는다")
		@ParameterizedTest(name = "{0}")
		@MethodSource("com.commerce.payment.infrastructure.pg.toss.TossPaymentGatewayAdapterCancelTest#loggedReplies")
		void anyReply_leavesNoSecretOrPersonalDataInLogs(String description, Reply reply) {
			server.reply(reply);
			server.reply(reply);

			adapter.cancel(request(), PgCallSource.MEMBER_REQUEST);
			findRefundCancel();

			assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
				.doesNotContain(FAKE_SECRET_KEY)
				.doesNotContain(FAKE_SECRET_BASE64)
				.doesNotContain(PHONE_NUMBER)
				.doesNotContain(CARD_NUMBER));
		}
	}

	// ── 값 ───────────────────────────────────────────────────────

	static Stream<Arguments> mismatchedOkBodies() {
		return Stream.of(
			Arguments.of("취소 내역 없음", cancelBody(TOTAL_AMOUNT)),
			Arguments.of("취소 내역 null", "{\"status\":\"DONE\",\"balanceAmount\":1000,\"cancels\":null}"),
			Arguments.of("다른 환불의 표시만 있음", cancelBody(700, cancel(OTHER_REFUND_KEY + "-0", "DONE", REFUND_AMOUNT))),
			Arguments.of("표시 없는 취소만 있음",
				cancelBody(700, cancelWithReason("직접 취소", "DONE", REFUND_AMOUNT, "tx-manual"))),
			Arguments.of("이 환불의 표시가 붙은 취소가 DONE이 아님",
				cancelBody(TOTAL_AMOUNT, cancel(PG_IDEMPOTENCY_KEY, "IN_PROGRESS", REFUND_AMOUNT)))
		);
	}

	static Stream<Arguments> codelessReplies() {
		return Stream.of(
			Arguments.of(502, "<html>Bad Gateway</html>", true),
			Arguments.of(504, "", true),
			Arguments.of(500, "{}", true),
			Arguments.of(429, "", true),
			Arguments.of(400, "", false),
			Arguments.of(403, "{\"message\":\"코드 없음\"}", false)
		);
	}

	static Stream<Arguments> notCancelableCodes() {
		return Stream.of(
			Arguments.of(403, "EXCEED_MAX_REFUND_DUE", RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			Arguments.of(403, "NOT_ALLOWED_PARTIAL_REFUND", RefundReviewCode.CANCEL_NOT_ALLOWED),
			Arguments.of(403, "NOT_SUPPORTED_REFUND", RefundReviewCode.CANCEL_NOT_ALLOWED),
			Arguments.of(400, "REFUND_REJECTED", RefundReviewCode.PG_REFUND_REJECTED)
		);
	}

	static Stream<Arguments> claimedCanceledCodes() {
		return Stream.of(
			Arguments.of(400, "ALREADY_CANCELED_PAYMENT"),
			Arguments.of(400, "ALREADY_REFUND_PAYMENT"),
			Arguments.of(403, "NOT_CANCELABLE_AMOUNT"),
			Arguments.of(400, "NOT_MATCHES_REFUNDABLE_AMOUNT"),
			Arguments.of(403, "NOT_CANCELABLE_PAYMENT")
		);
	}

	static Stream<Arguments> undocumentedCodes() {
		return Stream.of(
			Arguments.of(400, "SOMETHING_NEW_FROM_TOSS", false),
			Arguments.of(400, "PROVIDER_ERROR", false),
			Arguments.of(500, "UNLISTED_INTERNAL_ERROR", true)
		);
	}

	static Stream<Arguments> rejectedCodes() {
		return Stream.of(
			Arguments.of(400, "INVALID_REQUEST", false),
			Arguments.of(500, "FAILED_REFUND_PROCESS", true),
			Arguments.of(400, "ALREADY_REFUNDING_PAYMENT", false),
			Arguments.of(400, "ALREADY_PROCESSING_REQUEST", false),
			Arguments.of(401, "UNAUTHORIZED_KEY", false),
			Arguments.of(400, "INVALID_API_KEY", false),
			Arguments.of(403, "FORBIDDEN_CONSECUTIVE_REQUEST", false),
			Arguments.of(403, "EXCEED_MAX_REFUND_AMOUNT", false),
			Arguments.of(404, "NOT_FOUND_PAYMENT", false)
		);
	}

	static Stream<Arguments> authFailureCodes() {
		return Stream.of(
			Arguments.of(401, "UNAUTHORIZED_KEY"),
			Arguments.of(400, "INVALID_API_KEY")
		);
	}

	static Stream<Arguments> authFailureReplies() {
		return Stream.of(
			Arguments.of(401, "UNAUTHORIZED_KEY", true),
			Arguments.of(400, "INVALID_API_KEY", true),
			Arguments.of(400, "INVALID_REQUEST", false),
			Arguments.of(403, "API_KEY_ACCESS_DENIED", false),
			Arguments.of(500, "FAILED_REFUND_PROCESS", false)
		);
	}

	static Stream<Arguments> documentedCodes() throws IOException {
		return documentedCodeRows().entrySet().stream()
			.map(row -> Arguments.of(row.getValue(), row.getKey()));
	}

	static Stream<Arguments> unansweredLookupReplies() {
		return Stream.of(
			Arguments.of("404 NOT_FOUND_PAYMENT", 404, errorBody("NOT_FOUND_PAYMENT", "존재하지 않는 결제 정보 입니다."),
				"NOT_FOUND_PAYMENT"),
			Arguments.of("400 본문 없음", 400, "", null),
			Arguments.of("200 읽지 못한 본문", 200, "not-json", null)
		);
	}

	static Stream<Arguments> foreignCancels() {
		return Stream.of(
			Arguments.of("끝난 직접 취소", cancelWithReason("구매자 요청으로 직접 취소", "DONE", 100, "tx-manual")),
			Arguments.of("끝나지 않은 직접 취소", cancelWithReason("구매자 요청으로 직접 취소", "IN_PROGRESS", 100, "tx-manual")),
			Arguments.of("사유가 없는 취소", "{\"transactionKey\":\"tx-no-reason\",\"cancelAmount\":100,"
				+ "\"cancelStatus\":\"DONE\",\"canceledAt\":\"" + CANCELED_AT + "\"}"),
			Arguments.of("사유가 빈 취소", cancelWithReason("", "DONE", 100, "tx-blank")),
			Arguments.of("대괄호 없이 환불 키로 시작하는 사유",
				cancelWithReason(OTHER_REFUND_KEY + "-0 ORDER_CANCELED", "DONE", 100, "tx-no-bracket"))
		);
	}

	static Stream<Arguments> loggedReplies() {
		return Stream.of(
			Arguments.of("정상 응답", Reply.of(200, cancelBody(TOTAL_AMOUNT - REFUND_AMOUNT,
				cancel(PG_IDEMPOTENCY_KEY, "DONE", REFUND_AMOUNT)))),
			Arguments.of("해석할 수 없는 응답", Reply.of(200, "{\"mobilePhone\":\"" + PHONE_NUMBER + "\"")),
			Arguments.of("문서에 없는 코드", Reply.of(400, "{\"code\":\"SOMETHING_NEW\",\"message\":\"" + PHONE_NUMBER + "\"}")),
			Arguments.of("5xx", Reply.of(500, "{\"code\":\"COMMON_ERROR\",\"mobilePhone\":\"" + PHONE_NUMBER + "\"}"))
		);
	}

	/** '취소 답' 표에서 문서에 있는 코드가 가는 뜻 */
	private static PgCancelAnswer expectedMeaning(String code) {
		return switch (code) {
			case "EXCEED_MAX_REFUND_DUE" -> PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_DEADLINE_EXPIRED);
			case "NOT_ALLOWED_PARTIAL_REFUND", "NOT_SUPPORTED_REFUND" ->
				PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_NOT_ALLOWED);
			case "REFUND_REJECTED" -> PgCancelAnswer.notCancelable(RefundReviewCode.PG_REFUND_REJECTED);
			case "ALREADY_CANCELED_PAYMENT", "ALREADY_REFUND_PAYMENT", "NOT_CANCELABLE_AMOUNT",
				 "NOT_MATCHES_REFUNDABLE_AMOUNT", "NOT_CANCELABLE_PAYMENT" ->
				PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED);
			default -> PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED);
		};
	}

	/** '전체 에러 목록' 사본의 코드와 그 HTTP 상태 */
	private static Map<String, Integer> documentedCodeRows() throws IOException {
		String text;
		try (InputStream in = TossPaymentGatewayAdapterCancelTest.class.getResourceAsStream(ERROR_CODES_RESOURCE)) {
			assertThat(in).as("'전체 에러 목록' 사본이 테스트 자원에 있어야 한다").isNotNull();
			text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		Map<String, Integer> codes = new LinkedHashMap<>();
		Matcher matcher = ERROR_CODE_ROW.matcher(text);
		while (matcher.find()) {
			codes.put(matcher.group(2), Integer.parseInt(matcher.group(1)));
		}
		return codes;
	}

	/** 토스 취소 응답처럼 카드 정보와 개인정보를 함께 싣는다 */
	static String cancelBody(long balanceAmount, String... cancels) {
		String status = cancels.length == 0 ? "DONE" : balanceAmount == 0 ? "CANCELED" : "PARTIAL_CANCELED";
		return "{\"status\":\"" + status + "\",\"orderId\":\"PAY-01CANCELTEST\",\"paymentKey\":\"" + PG_PAYMENT_KEY
			+ "\",\"totalAmount\":" + TOTAL_AMOUNT + ",\"balanceAmount\":" + balanceAmount
			+ ",\"method\":\"카드\",\"mobilePhone\":\"" + PHONE_NUMBER + "\",\"card\":{\"number\":\"" + CARD_NUMBER
			+ "\"},\"cancels\":[" + String.join(",", cancels) + "]}";
	}

	static String cancel(String pgIdempotencyKey, String cancelStatus, long amount) {
		return cancel(pgIdempotencyKey, cancelStatus, amount, "tx-" + pgIdempotencyKey, CANCELED_AT);
	}

	static String cancel(String pgIdempotencyKey, String cancelStatus, long amount, String transactionKey,
		String canceledAt) {
		return "{\"transactionKey\":\"" + transactionKey + "\",\"cancelReason\":\"[" + pgIdempotencyKey
			+ "] ORDER_CANCELED\",\"cancelAmount\":" + amount + ",\"cancelStatus\":\"" + cancelStatus
			+ "\",\"canceledAt\":\"" + canceledAt + "\",\"refundableAmount\":0,\"cardDiscountAmount\":0,"
			+ "\"receiptKey\":null,\"cancelRequestId\":null}";
	}

	static String cancelWithReason(String cancelReason, String cancelStatus, long amount, String transactionKey) {
		return "{\"transactionKey\":\"" + transactionKey + "\",\"cancelReason\":\"" + cancelReason
			+ "\",\"cancelAmount\":" + amount + ",\"cancelStatus\":\"" + cancelStatus
			+ "\",\"canceledAt\":\"" + CANCELED_AT + "\"}";
	}

	static String errorBody(String code, String message) {
		return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}";
	}

	// ── 확인 ─────────────────────────────────────────────────────

	private static PgCancelRequest request() {
		return request(PG_IDEMPOTENCY_KEY, REFUND_AMOUNT);
	}

	private static PgCancelRequest request(String pgIdempotencyKey, long amount) {
		return new PgCancelRequest(
			PG_PAYMENT_KEY, REFUND_KEY, pgIdempotencyKey, RefundReason.ORDER_CANCELED, amount, null);
	}

	private PgRefundLookupResult findRefundCancel() {
		return adapter.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, REFUND_AMOUNT, PgCallSource.BATCH);
	}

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

	private static void assertPending(PgCancelResult result, RefundPendingAnswer pendingAnswer) {
		assertThat(result.answer()).isEqualTo(PgCancelAnswer.undetermined(pendingAnswer));
	}

	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.fieldNames().forEachRemaining(names::add);
		return names;
	}
}
