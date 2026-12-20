package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 토스 테스트 환경을 실제로 불러, 환불 취소 요청 모양으로 전액·부분 취소와 같은 키 재전송이 성립하고 취소 내역에서 이
 * 환불의 결제사 취소가 갈리는지, 잔액 확인 값이 지금 잔액과 다른 취소를 토스가 거절하는지, 직접 보낸 취소가 서버가
 * 보내지 않은 취소로 갈리는지, 취소될 수 없음과 인증 실패 대표 코드가 정한 갈래로 나뉘는지 본다. 다른 테스트는 토스를
 * 흉내 낸 응답을 쓰므로, 토스가 취소 사유를 바꿔 저장하거나 문서와 다른 코드로 답하면 여기서만 드러난다.
 *
 * <p>{@code ./gradlew sandboxTest}로 손으로 돌리고 값은 git이 무시하는 {@code .env.sandbox}에서 받는다. 승인·취소를
 * 실제로 태우는 테스트는 스위치를 켜고 결제창 인증으로 받은 카드 결제 키를 넣었을 때만 돈다.
 */
@Tag("sandbox")
@DisplayName("토스 테스트 환경 환불 취소")
class TossPaymentGatewayAdapterCancelSandboxTest {

	private static final String SECRET_KEY_ENV = "LOCAL_TOSSPAYMENTS_SECRET_KEY";

	/** 결제 키를 소모하는 승인·취소를 켜는 스위치. {@code true}일 때만 켜진다 */
	private static final String CANCEL_SWITCH_ENV = "LOCAL_TOSSPAYMENTS_CANCEL_SANDBOX_ENABLED";

	private static final String FULL_CANCEL_PAYMENT_KEY_ENV = "LOCAL_TOSSPAYMENTS_FULL_CANCEL_PAYMENT_KEY";
	private static final String FULL_CANCEL_ORDER_ID_ENV = "LOCAL_TOSSPAYMENTS_FULL_CANCEL_ORDER_ID";
	private static final String PARTIAL_CANCEL_PAYMENT_KEY_ENV = "LOCAL_TOSSPAYMENTS_PARTIAL_CANCEL_PAYMENT_KEY";
	private static final String PARTIAL_CANCEL_ORDER_ID_ENV = "LOCAL_TOSSPAYMENTS_PARTIAL_CANCEL_ORDER_ID";
	private static final String REFUNDABLE_CANCEL_PAYMENT_KEY_ENV = "LOCAL_TOSSPAYMENTS_REFUNDABLE_CANCEL_PAYMENT_KEY";
	private static final String REFUNDABLE_CANCEL_ORDER_ID_ENV = "LOCAL_TOSSPAYMENTS_REFUNDABLE_CANCEL_ORDER_ID";

	private static final String BASE_URL = "https://api.tosspayments.com";

	/** 토스 결제 키 형식과 달라 실재할 수 없는 값 */
	private static final String UNKNOWN_PG_PAYMENT_ID = "sandbox-no-such-payment-key";

	/** 형식만 흉내 낸 틀린 키 */
	private static final String WRONG_SECRET_KEY = "test_sk_WrongKeyForSandboxTest01";

	private static final String TEST_CODE_HEADER = "TossPayments-Test-Code";

	/** 결제창을 이 금액으로 열어 인증한다 */
	private static final long APPROVED_AMOUNT = 1_000;
	private static final long FIRST_PARTIAL_AMOUNT = 300;
	private static final long SECOND_PARTIAL_AMOUNT = APPROVED_AMOUNT - FIRST_PARTIAL_AMOUNT;
	private static final long STALE_BALANCE_CANCEL_AMOUNT = 200;
	private static final long SMALL_CANCEL_AMOUNT = 100;

	/** 사유가 서버의 표시로 시작하지 않는 취소. 상점관리자에서 직접 한 취소를 흉내 낸다 */
	private static final String MERCHANT_CANCEL_REASON = "상점관리자 직접 취소";

	private static final ObjectMapper JSON = new ObjectMapper();

	@DisplayName("승인 금액 전부를 취소하면 이 환불의 취소로 성립하고, 같은 키로 다시 보내도 취소가 하나이며 사유가 보낸 그대로 남는다")
	@Test
	void cancel_wholeApprovedAmount_succeedsOnceWithReasonKept() {
		String secretKey = requiredTestSecretKey();
		requireCancelSwitchOn();
		String pgPaymentKey = shortLivedValue(FULL_CANCEL_PAYMENT_KEY_ENV);
		String orderId = shortLivedValue(FULL_CANCEL_ORDER_ID_ENV);
		TossPaymentGatewayAdapter adapter = adapter(secretKey);
		approveCard(adapter, pgPaymentKey, orderId);

		PgCancelRequest request = firstCancel(pgPaymentKey, APPROVED_AMOUNT);
		PgCancelResult first = adapter.cancel(request, PgCallSource.BATCH);
		PgCancelResult resent = adapter.cancel(request, PgCallSource.BATCH);
		PgRefundLookupResult lookup =
			adapter.findRefundCancel(pgPaymentKey, request.refundKey(), APPROVED_AMOUNT, PgCallSource.BATCH);

		PgRefundCancel cancel = onlySucceededCancel(first, APPROVED_AMOUNT);
		assertThat(onlySucceededCancel(resent, APPROVED_AMOUNT).transactionKey()).isEqualTo(cancel.transactionKey());
		assertThat(lookup.lookup().outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
		assertThat(lookup.lookup().cancels()).extracting(PgRefundCancel::transactionKey)
			.containsExactly(cancel.transactionKey());
		assertThat(lookup.lookup().balanceAmount()).isZero();
		assertThat(cancelReasons(secretKey, pgPaymentKey)).containsExactly(cancelReason(request));
	}

	@DisplayName("나눠 취소하면 응답과 조회의 취소 내역에서 각 환불이 자기 취소만 가르고, 같은 키로 다시 보내도 취소가 늘지 않는다")
	@Test
	void cancel_partially_eachRefundPicksOnlyItsOwnCancel() {
		String secretKey = requiredTestSecretKey();
		requireCancelSwitchOn();
		String pgPaymentKey = shortLivedValue(PARTIAL_CANCEL_PAYMENT_KEY_ENV);
		String orderId = shortLivedValue(PARTIAL_CANCEL_ORDER_ID_ENV);
		TossPaymentGatewayAdapter adapter = adapter(secretKey);
		approveCard(adapter, pgPaymentKey, orderId);

		PgCancelRequest firstRequest = firstCancel(pgPaymentKey, FIRST_PARTIAL_AMOUNT);
		PgCancelResult first = adapter.cancel(firstRequest, PgCallSource.BATCH);
		PgCancelResult resent = adapter.cancel(firstRequest, PgCallSource.BATCH);
		PgCancelRequest secondRequest = firstCancel(pgPaymentKey, SECOND_PARTIAL_AMOUNT);
		PgCancelResult second = adapter.cancel(secondRequest, PgCallSource.BATCH);

		PgRefundCancel firstCancel = onlySucceededCancel(first, FIRST_PARTIAL_AMOUNT);
		PgRefundCancel secondCancel = onlySucceededCancel(second, SECOND_PARTIAL_AMOUNT);
		assertThat(onlySucceededCancel(resent, FIRST_PARTIAL_AMOUNT).transactionKey())
			.isEqualTo(firstCancel.transactionKey());
		assertThat(secondCancel.transactionKey()).isNotEqualTo(firstCancel.transactionKey());

		PgRefundLookupResult firstLookup = adapter.findRefundCancel(
			pgPaymentKey, firstRequest.refundKey(), FIRST_PARTIAL_AMOUNT, PgCallSource.BATCH);
		PgRefundLookupResult secondLookup = adapter.findRefundCancel(
			pgPaymentKey, secondRequest.refundKey(), SECOND_PARTIAL_AMOUNT, PgCallSource.BATCH);
		assertThat(firstLookup.lookup().cancels()).extracting(PgRefundCancel::transactionKey)
			.containsExactly(firstCancel.transactionKey());
		assertThat(secondLookup.lookup().cancels()).extracting(PgRefundCancel::transactionKey)
			.containsExactly(secondCancel.transactionKey());
		assertThat(secondLookup.lookup().balanceAmount()).isZero();
		assertThat(cancelReasons(secretKey, pgPaymentKey))
			.containsExactly(cancelReason(firstRequest), cancelReason(secondRequest));
	}

	@DisplayName("잔액 확인 값은 맞으면 성립하고 옛 값이면 잔액과 취소 내역을 바꾸지 않고 거절되며, 값 없이 성립한 키에 값을 실어 "
		+ "다시 보내면 처음 답이 돌아오고, 직접 보낸 취소는 서버가 보내지 않은 취소로 나온다")
	@Test
	void cancel_withRefundableAmount_isCheckedAgainstBalanceAndDirectCancelIsForeign() {
		String secretKey = requiredTestSecretKey();
		requireCancelSwitchOn();
		String pgPaymentKey = shortLivedValue(REFUNDABLE_CANCEL_PAYMENT_KEY_ENV);
		String orderId = shortLivedValue(REFUNDABLE_CANCEL_ORDER_ID_ENV);
		TossPaymentGatewayAdapter adapter = adapter(secretKey);
		approveCard(adapter, pgPaymentKey, orderId);
		long balanceAfterFirst = APPROVED_AMOUNT - FIRST_PARTIAL_AMOUNT;

		PgCancelRequest matching = firstCancel(pgPaymentKey, FIRST_PARTIAL_AMOUNT, (long)APPROVED_AMOUNT);
		PgRefundCancel matchingCancel =
			onlySucceededCancel(adapter.cancel(matching, PgCallSource.BATCH), FIRST_PARTIAL_AMOUNT);

		PgCancelRequest stale = firstCancel(pgPaymentKey, STALE_BALANCE_CANCEL_AMOUNT, (long)APPROVED_AMOUNT);
		PgCancelResult rejected = adapter.cancel(stale, PgCallSource.BATCH);
		assertThat(rejected.pgCode()).isEqualTo("NOT_MATCHES_REFUNDABLE_AMOUNT");
		assertThat(rejected.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED));
		assertThat(adapter.findRefundCancel(
			pgPaymentKey, stale.refundKey(), STALE_BALANCE_CANCEL_AMOUNT, PgCallSource.BATCH).lookup())
			.isEqualTo(PgRefundLookup.none(balanceAfterFirst));
		PgRefundLookup matchingLookup = adapter.findRefundCancel(
			pgPaymentKey, matching.refundKey(), FIRST_PARTIAL_AMOUNT, PgCallSource.BATCH).lookup();
		assertThat(matchingLookup.cancels()).extracting(PgRefundCancel::transactionKey)
			.containsExactly(matchingCancel.transactionKey());
		assertThat(matchingLookup.balanceAmount()).isEqualTo(balanceAfterFirst);
		assertThat(matchingLookup.foreignCancelExists()).isFalse();

		PgCancelRequest withoutBalance = firstCancel(pgPaymentKey, SMALL_CANCEL_AMOUNT, null);
		PgRefundCancel withoutBalanceCancel =
			onlySucceededCancel(adapter.cancel(withoutBalance, PgCallSource.BATCH), SMALL_CANCEL_AMOUNT);
		// 지금 잔액을 실어, 토스가 값을 새로 따졌다면 두 번째 취소가 성립해 드러나게 한다.
		long balanceNow = balanceAfterFirst - SMALL_CANCEL_AMOUNT;
		PgCancelResult resent = adapter.cancel(withRefundableAmount(withoutBalance, balanceNow), PgCallSource.BATCH);
		assertThat(onlySucceededCancel(resent, SMALL_CANCEL_AMOUNT).transactionKey())
			.isEqualTo(withoutBalanceCancel.transactionKey());
		assertThat(cancelReasons(secretKey, pgPaymentKey))
			.containsExactly(cancelReason(matching), cancelReason(withoutBalance));

		cancelDirectly(secretKey, pgPaymentKey, SMALL_CANCEL_AMOUNT);
		PgRefundLookup afterDirect = adapter.findRefundCancel(
			pgPaymentKey, matching.refundKey(), FIRST_PARTIAL_AMOUNT, PgCallSource.BATCH).lookup();
		assertThat(afterDirect.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
		assertThat(afterDirect.foreignCancelExists()).isTrue();
		assertThat(afterDirect.balanceAmount()).isEqualTo(balanceNow - SMALL_CANCEL_AMOUNT);
	}

	@DisplayName("틀린 시크릿 키로 취소하면 인증 실패이고 새 키로 보낼 수 있는 판단할 수 없음이다")
	@Test
	void cancel_whenSecretKeyWrong_isAuthFailureRejected() {
		requiredTestSecretKey();
		TossPaymentGatewayAdapter adapter = adapter(WRONG_SECRET_KEY);

		PgCancelResult result =
			adapter.cancel(firstCancel(UNKNOWN_PG_PAYMENT_ID, FIRST_PARTIAL_AMOUNT), PgCallSource.BATCH);

		assertThat(result.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED));
		assertThat(result.pgCode()).isEqualTo("UNAUTHORIZED_KEY");
		assertThat(result.authFailure()).isTrue();
		assertThat(result.gatewayFault()).isFalse();
		assertThat(result.callRecord().httpStatus()).isEqualTo(401);
	}

	@DisplayName("테스트 헤더로 만든 취소될 수 없다는 답은 그 까닭으로 바로 사람이 처리로 갈린다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("notCancelableCodes")
	void cancel_whenTestCodeNotCancelable_isNotCancelable(String code, int httpStatus, RefundReviewCode reviewCode) {
		PgCancelResult result = cancelWithTestCode(requiredTestSecretKey(), code);

		assertThat(result.pgCode()).as(testCodeNotAppliedMessage(code)).isEqualTo(code);
		assertThat(result.answer()).isEqualTo(PgCancelAnswer.notCancelable(reviewCode));
		assertThat(result.authFailure()).isFalse();
		assertThat(result.gatewayFault()).isFalse();
		assertThat(result.callRecord().httpStatus()).isEqualTo(httpStatus);
	}

	@DisplayName("테스트 헤더로 만든 인증 실패 답은 인증 실패이고 새 키로 보낼 수 있는 판단할 수 없음이다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("authFailureCodes")
	void cancel_whenTestCodeAuthFailure_isAuthFailureRejected(String code, int httpStatus) {
		PgCancelResult result = cancelWithTestCode(requiredTestSecretKey(), code);

		assertThat(result.pgCode()).as(testCodeNotAppliedMessage(code)).isEqualTo(code);
		assertThat(result.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED));
		assertThat(result.authFailure()).isTrue();
		assertThat(result.gatewayFault()).isFalse();
		assertThat(result.callRecord().httpStatus()).isEqualTo(httpStatus);
	}

	/** 토스 'API 에러 코드' 문서의 상태 코드와 '취소 답' 표의 까닭 */
	static Stream<Arguments> notCancelableCodes() {
		return Stream.of(
			Arguments.of("EXCEED_MAX_REFUND_DUE", 403, RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			Arguments.of("NOT_ALLOWED_PARTIAL_REFUND", 403, RefundReviewCode.CANCEL_NOT_ALLOWED),
			Arguments.of("NOT_SUPPORTED_REFUND", 403, RefundReviewCode.CANCEL_NOT_ALLOWED),
			Arguments.of("REFUND_REJECTED", 400, RefundReviewCode.PG_REFUND_REJECTED)
		);
	}

	static Stream<Arguments> authFailureCodes() {
		return Stream.of(
			Arguments.of("UNAUTHORIZED_KEY", 401),
			Arguments.of("INVALID_API_KEY", 400)
		);
	}

	private static TossPaymentGatewayAdapter adapter(String secretKey) {
		return new TossPaymentGatewayAdapter(new TossClient(properties(secretKey)), new ObjectMapper());
	}

	private static TossProperties properties(String secretKey) {
		return new TossProperties(secretKey, BASE_URL,
			new TossProperties.Timeout(Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(5),
				Duration.ofSeconds(65)));
	}

	private static void approveCard(TossPaymentGatewayAdapter adapter, String pgPaymentKey, String orderId) {
		Payment payment = Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, orderId, orderId, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());

		PgApproveResult result = adapter.approve(payment, APPROVED_AMOUNT, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome())
			.as("결제창을 %d원 카드로 인증하고 10분 안에 돌려야 승인된다", APPROVED_AMOUNT)
			.isEqualTo(PgApproveResult.Outcome.APPROVED);
		assertThat(result.payment().method()).isEqualTo(PgMethod.CARD);
		assertThat(result.payment().amount()).isEqualTo(APPROVED_AMOUNT);
	}

	/** 새 환불의 첫 취소 요청. 환불 키는 서버가 발급하는 것과 같은 모양이다 */
	private static PgCancelRequest firstCancel(String pgPaymentKey, long amount) {
		return firstCancel(pgPaymentKey, amount, null);
	}

	private static PgCancelRequest firstCancel(String pgPaymentKey, long amount, Long refundableAmount) {
		String refundKey = "RF-" + UUID.randomUUID().toString().replace("-", "");
		return new PgCancelRequest(
			pgPaymentKey, refundKey, refundKey + "-0", RefundReason.ORDER_CANCELED, amount, refundableAmount);
	}

	/** 같은 토스 멱등 키로 잔액 확인 값만 바꾼 요청 */
	private static PgCancelRequest withRefundableAmount(PgCancelRequest request, long refundableAmount) {
		return new PgCancelRequest(request.pgPaymentKey(), request.refundKey(), request.pgIdempotencyKey(),
			request.reason(), request.amount(), refundableAmount);
	}

	/** 상점관리자에서 직접 취소한 것처럼, 서버의 표시가 없는 사유로 토스에 바로 취소를 보낸다 */
	private static void cancelDirectly(String secretKey, String pgPaymentKey, long amount) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("cancelReason", MERCHANT_CANCEL_REASON);
		body.put("cancelAmount", amount);

		HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/v1/payments/" + pgPaymentKey + "/cancel"))
			.timeout(Duration.ofSeconds(10))
			.header("Authorization", authorization(secretKey))
			.header("Idempotency-Key", "direct-" + UUID.randomUUID())
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(toJson(body)))
			.build();
		HttpResponse<String> response = send(request);
		assertThat(response.statusCode()).as("직접 보낸 취소의 응답 상태").isEqualTo(200);
	}

	private static String cancelReason(PgCancelRequest request) {
		return "[" + request.pgIdempotencyKey() + "] " + request.reason().name();
	}

	private static PgRefundCancel onlySucceededCancel(PgCancelResult result, long amount) {
		assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(result.answer().cancels()).hasSize(1);
		PgRefundCancel cancel = result.answer().cancels().get(0);
		assertThat(cancel.done()).isTrue();
		assertThat(cancel.amount()).isEqualTo(amount);
		assertThat(cancel.transactionKey()).isNotBlank();
		return cancel;
	}

	/**
	 * 어댑터는 이 헤더를 싣지 않으므로 어댑터와 같은 모양의 취소 요청을 테스트가 직접 보내고, 답은 어댑터의 분류기로
	 * 나눈다. 결제 키가 없어도 돌도록 실재하지 않는 결제 키로 보낸다.
	 */
	private static PgCancelResult cancelWithTestCode(String secretKey, String testCode) {
		PgCancelRequest request = firstCancel(UNKNOWN_PG_PAYMENT_ID, FIRST_PARTIAL_AMOUNT);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("cancelReason", cancelReason(request));
		body.put("cancelAmount", request.amount());

		HttpRequest httpRequest = HttpRequest.newBuilder(
				URI.create(BASE_URL + "/v1/payments/" + request.pgPaymentKey() + "/cancel"))
			.timeout(Duration.ofSeconds(10))
			.header("Authorization", authorization(secretKey))
			.header("Idempotency-Key", request.pgIdempotencyKey())
			.header(TEST_CODE_HEADER, testCode)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(toJson(body)))
			.build();
		HttpResponse<String> response = send(httpRequest);

		TossCancelClassifier classifier = new TossCancelClassifier(new TossCallRecords(new ObjectMapper()));
		return classifier.cancel(
			TossExchange.responded(response.statusCode(), response.body()), request.refundKey(), request.amount());
	}

	private static String testCodeNotAppliedMessage(String code) {
		return "%s 헤더 %s 가 적용되지 않았다. 토스가 결제 키를 헤더보다 먼저 확인하면 이 확인은 승인된 결제 키로 해야 한다"
			.formatted(TEST_CODE_HEADER, code);
	}

	/** 취소 내역의 사유를 순서대로 읽는다. 어댑터는 사유 문자열을 밖으로 내지 않으므로 결제를 직접 조회한다 */
	private static List<String> cancelReasons(String secretKey, String pgPaymentKey) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/v1/payments/" + pgPaymentKey))
			.timeout(Duration.ofSeconds(10))
			.header("Authorization", authorization(secretKey))
			.GET()
			.build();
		HttpResponse<String> response = send(request);
		assertThat(response.statusCode()).as("결제 조회 응답 상태").isEqualTo(200);

		List<String> reasons = new ArrayList<>();
		try {
			for (JsonNode cancel : JSON.readTree(response.body()).path("cancels")) {
				reasons.add(cancel.path("cancelReason").asText(null));
			}
		} catch (IOException ex) {
			throw new IllegalStateException("결제 조회 응답을 읽지 못했다", ex);
		}
		return reasons;
	}

	private static HttpResponse<String> send(HttpRequest request) {
		try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
			return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (IOException ex) {
			throw new IllegalStateException("토스 테스트 환경을 부르지 못했다: " + ex.getClass().getSimpleName());
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("토스 테스트 환경을 부르다 중단됐다");
		}
	}

	private static String authorization(String secretKey) {
		return "Basic " + Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));
	}

	private static String toJson(Map<String, Object> body) {
		try {
			return JSON.writeValueAsString(body);
		} catch (IOException ex) {
			throw new IllegalStateException("요청 본문을 만들지 못했다", ex);
		}
	}

	/** 키가 없으면 건너뛰지 않고 실패한다. 건너뛰면 표가 틀려도 통과한 것처럼 보인다 */
	private static String requiredTestSecretKey() {
		String value = System.getenv(SECRET_KEY_ENV);
		assertThat(value)
			.as("%s 가 없어 토스 테스트 환경을 부르지 못했다. .env.sandbox 를 채우고 다시 돌린다", SECRET_KEY_ENV)
			.isNotBlank();
		assertThat(value.startsWith("test_"))
			.as("%s 는 test_로 시작하는 테스트 키여야 한다", SECRET_KEY_ENV)
			.isTrue();
		return value;
	}

	/** 결제 키를 소모하고 돈을 움직이는 호출이라 평소에는 꺼 둔다 */
	private static void requireCancelSwitchOn() {
		assumeTrue("true".equals(System.getenv(CANCEL_SWITCH_ENV)),
			CANCEL_SWITCH_ENV + " 가 true가 아니라 승인·취소를 부르지 않는다");
	}

	/** 결제창 인증으로 받아 한 번 쓰면 소모되는 값이라, 없으면 그 테스트만 건너뛴다 */
	private static String shortLivedValue(String name) {
		String value = System.getenv(name);
		assumeTrue(value != null && !value.isBlank(), name + " 가 없어 건너뛴다. 결제창 인증으로 새로 받아 넣는다");
		return value;
	}
}
