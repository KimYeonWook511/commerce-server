package com.commerce.stock.presentation.http.request;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.exception.InvalidRequestException;
import com.commerce.product.presentation.http.request.ProductIdPath;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockRules;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 늘리기·줄이기의 재고 멱등 키와 본문을 읽는다. 타입이 있는 필드로 받으면 int를 넘는 변경 수량이나 목록 밖의 사유가
 * 어느 필드 탓인지 없이 거부되고, 1.5나 "2" 같은 변경 수량이 정수로 바뀌어 받아들여지기 때문에 JSON 트리에서 읽는다.
 * 틀린 값은 모두 모아 한 번에 거부한다.
 */
public final class StockChangeRequest {

	private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
	private static final String REASON = "reason";
	private static final String QUANTITY = "quantity";
	private static final String MEMO = "memo";

	private static final String IDEMPOTENCY_KEY_REASON =
		"재고 멱등 키는 1자 이상 " + StockRules.IDEMPOTENCY_KEY_MAX_LENGTH + "자 이하여야 합니다";
	private static final String INCREASE_REASON_REASON = "늘리는 사유는 INBOUND, ADJUSTMENT 중 하나여야 합니다";
	private static final String DECREASE_REASON_REASON = "줄이는 사유는 DISPOSAL, ADJUSTMENT 중 하나여야 합니다";
	private static final String QUANTITY_REASON = "변경 수량은 " + StockRules.CHANGE_QUANTITY_MIN + " 이상 "
		+ StockRules.CHANGE_QUANTITY_MAX + " 이하인 정수여야 합니다";
	private static final String MEMO_REASON =
		"메모는 앞뒤 공백을 떼고 " + StockRules.MEMO_MAX_LENGTH + "자 이하인 문자열이어야 합니다";

	private static final int INCREASE = 1;
	private static final int DECREASE = -1;

	private StockChangeRequest() {
	}

	/** 본문이 JSON 객체가 아니면 필드를 가릴 수 없어 {@code data} 없이 거부한다 */
	public static StockChangeCommand readIncrease(
		String productId, Long operatorMemberId, String idempotencyKey, JsonNode body
	) {
		return read(INCREASE, INCREASE_REASON_REASON, productId, operatorMemberId, idempotencyKey, body);
	}

	/** {@link #readIncrease}와 같고, 받는 사유만 다르다 */
	public static StockChangeCommand readDecrease(
		String productId, Long operatorMemberId, String idempotencyKey, JsonNode body
	) {
		return read(DECREASE, DECREASE_REASON_REASON, productId, operatorMemberId, idempotencyKey, body);
	}

	private static StockChangeCommand read(
		int sign, String reasonReason, String productId, Long operatorMemberId, String idempotencyKey, JsonNode body
	) {
		if (body == null || !body.isObject()) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		Map<String, String> errors = new LinkedHashMap<>();
		if (!StockRules.isValidIdempotencyKey(idempotencyKey)) {
			errors.put(IDEMPOTENCY_KEY, IDEMPOTENCY_KEY_REASON);
		}
		StockChangeReason reason = readReason(body.get(REASON), sign);
		if (reason == null) {
			errors.put(REASON, reasonReason);
		}
		Integer quantity = readQuantity(body.get(QUANTITY), errors);
		String memo = readMemo(body.get(MEMO), errors);
		if (!errors.isEmpty()) {
			throw new InvalidRequestException(errors);
		}

		return StockChangeCommand.builder()
			.operatorMemberId(operatorMemberId)
			.idempotencyKey(idempotencyKey)
			.productId(ProductIdPath.readOrNull(productId))
			.quantityChange(sign * quantity)
			.reason(reason)
			.memo(memo)
			.build();
	}

	/** 이름이 정확히 같고 이 동작에 쓸 수 있는 운영자 사유만 받는다. 아니면 null이다 */
	private static StockChangeReason readReason(JsonNode node, int sign) {
		if (node == null || !node.isTextual()) {
			return null;
		}
		for (StockChangeReason reason : StockChangeReason.values()) {
			if (reason.name().equals(node.textValue())) {
				return reason.isByOperator() && reason.allows(sign) ? reason : null;
			}
		}
		return null;
	}

	/** 정수 토큰만 받고, int로 좁히기 전에 범위를 본다. 좁힌 뒤에 보면 4294967297이 1이 되어 통과한다 */
	private static Integer readQuantity(JsonNode node, Map<String, String> errors) {
		BigInteger quantity = node == null || !node.isIntegralNumber() ? null : node.bigIntegerValue();
		if (!StockRules.isValidChangeQuantity(quantity)) {
			errors.put(QUANTITY, QUANTITY_REASON);
			return null;
		}
		return quantity.intValueExact();
	}

	private static String readMemo(JsonNode node, Map<String, String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		String memo = StockRules.normalizeMemo(node.textValue());
		if (!node.isTextual() || !StockRules.isValidMemo(memo)) {
			errors.put(MEMO, MEMO_REASON);
			return null;
		}
		return memo;
	}
}
