package com.commerce.payment.infrastructure.pg.toss;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgPaymentSnapshot;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgMethod;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 토스 답을 승인·다시 확인의 갈래로 나누고 호출 기록에 담을 값을 만든다.
 *
 * <p>승인 답에서 바로 실패는 토스 문서가 승인되지 않았다고 밝힌 코드만이다. 목록에 없는 코드는 문서에 없는
 * 코드까지 모두 판단할 수 없음으로 두어, 코드를 잘못 읽어도 다시 확인 한 번이 늦어질 뿐 돈이 빠진 결제가 실패로
 * 보이지 않는다. 서킷이 실패로 세는 것은 토스가 멈춘 신호(429, 5xx, 연결 실패, 읽기 시간 초과)뿐이다.
 */
class TossResponseClassifier {

	/** 토스 문서가 승인되지 않았다고 밝힌 승인 거절 코드. 늘릴 때는 토스 문서의 근거를 함께 적는다 */
	static final Set<String> DECLINE_CODES = Set.of(
		"REJECT_CARD_COMPANY", "REJECT_ACCOUNT_PAYMENT", "INVALID_REJECT_CARD", "INVALID_STOPPED_CARD",
		"INVALID_CARD_LOST_OR_STOLEN", "USER_ACCOUNT_ON_HOLD", "INVALID_CARD", "INVALID_CARD_NUMBER",
		"INVALID_CARD_EXPIRATION", "INVALID_CARD_PASSWORD", "INVALID_CARD_IDENTITY", "INVALID_CARD_COMPANY",
		"INVALID_PASSWORD", "INVALID_EASY_PAY", "NOT_SUPPORTED_CARD_TYPE", "NOT_SUPPORTED_METHOD",
		"NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN", "NOT_ALLOWED_INSTALLMENT_BELOW_AMOUNT", "NOT_ALLOWED_POINT_USE",
		"INVALID_CARD_INSTALLMENT_AMOUNT", "EXCEED_MAX_AMOUNT", "EXCEED_MAX_PAYMENT_AMOUNT",
		"EXCEED_MAX_DAILY_PAYMENT_COUNT", "EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT", "EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT",
		"EXCEED_UNKNOWN_CASE", "EXCEED_MAX_AUTH_COUNT", "BELOW_MINIMUM_AMOUNT", "PAY_PROCESS_CANCELED"
	);

	/** 이유를 밝히지 않은 거절. 다른 결제 번호나 결제창과 다른 금액으로 보내도 이 코드가 온다 */
	private static final String FORBIDDEN_REQUEST = "FORBIDDEN_REQUEST";

	/** 판단할 수 없음이고 그 문구를 거절 사유로 쓰지 않는 코드. 결제 세션 상태와 우리 요청·키 오류다 */
	private static final Set<String> UNDETERMINED_WITHOUT_REASON_CODES = Set.of(
		"NOT_FOUND_PAYMENT", "NOT_FOUND_PAYMENT_SESSION", "ALREADY_PROCESSED_PAYMENT",
		"UNAUTHORIZED_KEY", "INVALID_API_KEY", "INVALID_REQUEST", "INVALID_REQUIRED_PARAM", "INVALID_IDEMPOTENCY_KEY"
	);

	private static final String NOT_FOUND_PAYMENT = "NOT_FOUND_PAYMENT";

	private static final String DONE = "DONE";
	private static final Set<String> APPROVED_LOOKUP_STATUSES = Set.of(DONE, "CANCELED", "PARTIAL_CANCELED");
	private static final Set<String> NOT_APPROVABLE_STATUSES = Set.of("ABORTED", "EXPIRED");
	private static final Set<String> NOT_FINISHED_STATUSES = Set.of("READY", "IN_PROGRESS", "WAITING_FOR_DEPOSIT");

	/** 호출 기록에 남기는 응답 필드. 구매자 휴대폰 번호·계좌번호·예금주·영수증 링크는 여기 없다 */
	private static final List<String> ALLOWED_FIELDS = List.of(
		"status", "orderId", "paymentKey", "totalAmount", "balanceAmount", "method", "lastTransactionKey",
		"approvedAt", "code", "message"
	);
	private static final List<String> ALLOWED_FAILURE_FIELDS = List.of("code", "message");

	private static final String CONNECT_FAILURE = "CONNECT_FAILURE";
	private static final String READ_TIMEOUT = "READ_TIMEOUT";

	private static final int TOO_MANY_REQUESTS = 429;
	private static final int NOT_FOUND = 404;

	private final ObjectMapper objectMapper;

	TossResponseClassifier(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	PgApproveResult approve(TossExchange exchange) {
		if (!exchange.responded()) {
			return PgApproveResult.undetermined(false, false, null, true, transportRecord(exchange));
		}

		int status = exchange.httpStatus();
		JsonNode body = readObject(exchange.body());
		PgCallRecord callRecord = callRecord(exchange, body);

		if (isGatewayFault(status)) {
			return PgApproveResult.undetermined(true, false, null, true, callRecord);
		}
		if (isSuccessful(status)) {
			PgPaymentSnapshot approved = body != null && DONE.equals(text(body, "status")) ? approved(body) : null;
			return approved != null
				? PgApproveResult.approved(approved, callRecord)
				: PgApproveResult.undetermined(true, false, null, false, callRecord);
		}
		if (status / 100 != 4) {
			return PgApproveResult.undetermined(true, false, null, false, callRecord);
		}

		String code = body == null ? null : text(body, "code");
		String message = body == null ? null : text(body, "message");
		if (code != null && DECLINE_CODES.contains(code)) {
			return PgApproveResult.declined(message, callRecord);
		}
		if (FORBIDDEN_REQUEST.equals(code)) {
			return PgApproveResult.undetermined(true, true, null, false, callRecord);
		}
		if (code != null && UNDETERMINED_WITHOUT_REASON_CODES.contains(code)) {
			return PgApproveResult.undetermined(true, false, null, false, callRecord);
		}
		// 일시적인 오류라는 PROVIDER_ERROR도 승인 기한이 지나 끝난 결제에서 오므로 그 문구를 거절 사유로 남긴다.
		return PgApproveResult.undetermined(true, false, message, false, callRecord);
	}

	PgLookupResult lookup(TossExchange exchange) {
		if (!exchange.responded()) {
			return PgLookupResult.unanswered(true);
		}

		int status = exchange.httpStatus();
		if (isGatewayFault(status)) {
			return PgLookupResult.unanswered(true);
		}

		JsonNode body = readObject(exchange.body());
		if (body == null) {
			return PgLookupResult.unanswered(false);
		}
		if (status == NOT_FOUND && NOT_FOUND_PAYMENT.equals(text(body, "code"))) {
			return PgLookupResult.notFound();
		}
		if (!isSuccessful(status)) {
			return PgLookupResult.unanswered(false);
		}

		String paymentStatus = text(body, "status");
		String failureMessage = body.path("failure").isObject() ? text(body.path("failure"), "message") : null;
		if (paymentStatus != null && APPROVED_LOOKUP_STATUSES.contains(paymentStatus)) {
			PgPaymentSnapshot approved = approved(body);
			if (approved == null) {
				return PgLookupResult.unanswered(false);
			}
			// 이번 작업은 취소를 보내지 않으므로 CANCELED·PARTIAL_CANCELED는 밖에서 취소된 결제다. 그 취소를 환불과
			// 주문에 반영하는 일은 아직 없고, 환불 기능을 만들 때 정한다.
			return PgLookupResult.found(
				PgLookupResult.Status.APPROVED, approved, failureMessage, !DONE.equals(paymentStatus));
		}

		PgPaymentSnapshot payment = snapshot(body);
		if (payment.paymentNumber() == null) {
			return PgLookupResult.unanswered(false);
		}
		if (paymentStatus != null && NOT_APPROVABLE_STATUSES.contains(paymentStatus)) {
			return PgLookupResult.found(PgLookupResult.Status.NOT_APPROVABLE, payment, failureMessage, false);
		}
		if (paymentStatus != null && NOT_FINISHED_STATUSES.contains(paymentStatus)) {
			return PgLookupResult.found(PgLookupResult.Status.NOT_FINISHED, payment, failureMessage, false);
		}
		return PgLookupResult.unanswered(false);
	}

	/**
	 * 승인으로 볼 수 있는 결제만 돌려준다. 승인 금액이 1 이상이고 결제 번호·결제 키가 있어야 한다. 승인 금액은
	 * {@code totalAmount}다. 취소 뒤 남은 {@code balanceAmount}는 쓰지 않는다.
	 */
	private static PgPaymentSnapshot approved(JsonNode body) {
		PgPaymentSnapshot payment = snapshot(body);
		boolean valid = payment.amount() != null && payment.amount() >= 1
			&& payment.paymentNumber() != null && payment.pgPaymentKey() != null;
		return valid ? payment : null;
	}

	private static PgPaymentSnapshot snapshot(JsonNode body) {
		JsonNode totalAmount = body.get("totalAmount");
		Integer amount = totalAmount != null && totalAmount.isIntegralNumber() && totalAmount.canConvertToInt()
			? totalAmount.intValue()
			: null;
		return new PgPaymentSnapshot(
			text(body, "orderId"),
			text(body, "paymentKey"),
			amount,
			method(text(body, "method")),
			text(body, "lastTransactionKey"));
	}

	private static PgMethod method(String method) {
		if ("카드".equals(method)) {
			return PgMethod.CARD;
		}
		if ("간편결제".equals(method)) {
			return PgMethod.EASY_PAY;
		}
		return PgMethod.OTHER;
	}

	private PgCallRecord callRecord(TossExchange exchange, JsonNode body) {
		int status = exchange.httpStatus();
		if (body == null) {
			PgErrorType errorType = isSuccessful(status) ? PgErrorType.PARSE : PgErrorType.HTTP;
			return new PgCallRecord(errorType, null, status, unreadableResponse(exchange));
		}
		String resultCode = isSuccessful(status) ? text(body, "status") : text(body, "code");
		return new PgCallRecord(exchange.errorType(), resultCode, status, allowedFields(body, exchange));
	}

	private static PgCallRecord transportRecord(TossExchange exchange) {
		String marker = exchange.errorType() == PgErrorType.CONNECT ? CONNECT_FAILURE : READ_TIMEOUT;
		return new PgCallRecord(exchange.errorType(), null, null, marker);
	}

	private String allowedFields(JsonNode body, TossExchange exchange) {
		ObjectNode allowed = objectMapper.createObjectNode();
		copyValues(body, allowed, ALLOWED_FIELDS);
		JsonNode failure = body.get("failure");
		if (failure != null && failure.isObject()) {
			copyValues(failure, allowed.putObject("failure"), ALLOWED_FAILURE_FIELDS);
		}
		try {
			return objectMapper.writeValueAsString(allowed);
		} catch (Exception ex) {
			return unreadableResponse(exchange);
		}
	}

	private static void copyValues(JsonNode from, ObjectNode to, List<String> fields) {
		for (String field : fields) {
			JsonNode value = from.get(field);
			if (value != null && value.isValueNode()) {
				to.set(field, value);
			}
		}
	}

	private String unreadableResponse(TossExchange exchange) {
		ObjectNode summary = objectMapper.createObjectNode();
		summary.put("httpStatus", exchange.httpStatus());
		summary.put("bodyLength", exchange.body() == null ? 0 : exchange.body().getBytes(StandardCharsets.UTF_8).length);
		return summary.toString();
	}

	private JsonNode readObject(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			JsonNode node = objectMapper.readTree(body);
			return node != null && node.isObject() ? node : null;
		} catch (Exception ex) {
			return null;
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || !value.isTextual() || value.asText().isBlank()) {
			return null;
		}
		return value.asText();
	}

	private static boolean isSuccessful(int status) {
		return status / 100 == 2;
	}

	private static boolean isGatewayFault(int status) {
		return status == TOO_MANY_REQUESTS || status >= 500;
	}
}
