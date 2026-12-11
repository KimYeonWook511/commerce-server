package com.commerce.payment.infrastructure.pg.toss;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.domain.PgErrorType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 토스 응답 본문을 읽고 호출 기록에 담을 값을 만든다. 호출 기록에는 허용한 필드만 남긴다.
 */
final class TossCallRecords {

	/** 호출 기록에 남기는 응답 필드. 구매자 휴대폰 번호·계좌번호·예금주·영수증 링크는 여기 없다 */
	private static final List<String> ALLOWED_FIELDS = List.of(
		"status", "orderId", "paymentKey", "totalAmount", "balanceAmount", "method", "lastTransactionKey",
		"approvedAt", "code", "message"
	);
	private static final List<String> ALLOWED_FAILURE_FIELDS = List.of("code", "message");
	/** 이 환불의 결제사 취소를 다시 가를 수 있는 취소 내역 필드 */
	private static final List<String> ALLOWED_CANCEL_FIELDS = List.of(
		"transactionKey", "cancelAmount", "cancelStatus", "canceledAt", "cancelReason"
	);

	private static final String CONNECT_FAILURE = "CONNECT_FAILURE";
	private static final String READ_TIMEOUT = "READ_TIMEOUT";

	private final ObjectMapper objectMapper;

	TossCallRecords(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/** 응답을 받은 호출의 기록 값. 본문을 읽지 못했으면 {@code body}가 없다 */
	PgCallRecord responded(TossExchange exchange, JsonNode body) {
		int status = exchange.httpStatus();
		if (body == null) {
			PgErrorType errorType = exchange.successful() ? PgErrorType.PARSE : PgErrorType.HTTP;
			return new PgCallRecord(errorType, null, status, unreadableResponse(exchange));
		}
		String resultCode = exchange.successful() ? text(body, "status") : text(body, "code");
		return new PgCallRecord(exchange.errorType(), resultCode, status, allowedFields(body, exchange));
	}

	static PgCallRecord notResponded(TossExchange exchange) {
		String marker = exchange.errorType() == PgErrorType.CONNECT ? CONNECT_FAILURE : READ_TIMEOUT;
		return new PgCallRecord(exchange.errorType(), null, null, marker);
	}

	/** 본문이 JSON 객체일 때만 돌려준다 */
	JsonNode readObject(String body) {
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

	/** 비어 있지 않은 문자열 값만 돌려준다 */
	static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || !value.isTextual() || value.asText().isBlank()) {
			return null;
		}
		return value.asText();
	}

	private String allowedFields(JsonNode body, TossExchange exchange) {
		ObjectNode allowed = objectMapper.createObjectNode();
		copyValues(body, allowed, ALLOWED_FIELDS);
		JsonNode failure = body.get("failure");
		if (failure != null && failure.isObject()) {
			copyValues(failure, allowed.putObject("failure"), ALLOWED_FAILURE_FIELDS);
		}
		JsonNode cancels = body.get("cancels");
		if (cancels != null && cancels.isArray()) {
			ArrayNode allowedCancels = allowed.putArray("cancels");
			for (JsonNode cancel : cancels) {
				if (cancel.isObject()) {
					copyValues(cancel, allowedCancels.addObject(), ALLOWED_CANCEL_FIELDS);
				}
			}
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
}
