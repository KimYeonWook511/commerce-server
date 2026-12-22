package com.commerce.product.presentation.http.request;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.exception.InvalidRequestException;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.ProductRules;
import com.commerce.product.domain.ProductStatus;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 상품 등록·수정 본문을 JSON 트리에서 필드마다 읽는다. 타입이 있는 필드로 받으면 int를 넘는 가격이나 목록 밖의
 * 판매 상태가 어느 필드 탓인지 없이 거부되고, 1.5나 "1000" 같은 가격이 정수로 바뀌어 받아들여지기 때문이다.
 * 틀린 필드는 모두 모아 한 번에 거부한다.
 */
public final class ProductWriteRequest {

	private static final String NAME = "name";
	private static final String PRICE = "price";
	private static final String STATUS = "status";
	private static final String DESCRIPTION = "description";
	private static final String IMAGE_URL = "imageUrl";

	private static final String NAME_REASON =
		"상품 이름은 앞뒤 공백을 떼고 1자 이상 " + ProductRules.NAME_MAX_LENGTH + "자 이하인 문자열이어야 합니다";
	private static final String PRICE_REASON =
		"가격은 " + ProductRules.PRICE_MIN + " 이상 " + ProductRules.PRICE_MAX + " 이하인 정수여야 합니다";
	private static final String STATUS_REASON = "판매 상태는 ON_SALE, SOLD_OUT, STOPPED 중 하나여야 합니다";
	private static final String DESCRIPTION_REASON =
		"설명은 " + ProductRules.DESCRIPTION_MAX_LENGTH + "자 이하인 문자열이어야 합니다";
	private static final String IMAGE_URL_REASON = "대표 사진 주소는 " + ProductRules.IMAGE_URL_PREFIX
		+ "로 시작하는 " + ProductRules.IMAGE_URL_MAX_LENGTH + "자 이하인 문자열이어야 합니다";

	private ProductWriteRequest() {
	}

	/** 본문이 JSON 객체가 아니면 필드를 가릴 수 없어 {@code data} 없이 거부한다 */
	public static ProductWriteCommand read(JsonNode body) {
		if (body == null || !body.isObject()) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		Map<String, String> errors = new LinkedHashMap<>();
		String name = readName(body.get(NAME), errors);
		Integer price = readPrice(body.get(PRICE), errors);
		ProductStatus status = readStatus(body.get(STATUS), errors);
		String description = readDescription(body.get(DESCRIPTION), errors);
		String imageUrl = readImageUrl(body.get(IMAGE_URL), errors);
		if (!errors.isEmpty()) {
			throw new InvalidRequestException(errors);
		}

		return ProductWriteCommand.builder()
			.name(name)
			.price(price)
			.status(status)
			.description(description)
			.imageUrl(imageUrl)
			.build();
	}

	private static String readName(JsonNode node, Map<String, String> errors) {
		if (!isText(node)) {
			errors.put(NAME, NAME_REASON);
			return null;
		}
		String name = ProductRules.trim(node.textValue());
		if (!ProductRules.isValidName(name)) {
			errors.put(NAME, NAME_REASON);
			return null;
		}
		return name;
	}

	/** 정수 토큰만 받고, int로 좁히기 전에 범위를 본다. 좁힌 뒤에 보면 4294967297이 1이 되어 통과한다 */
	private static Integer readPrice(JsonNode node, Map<String, String> errors) {
		if (node == null || !node.isIntegralNumber()) {
			errors.put(PRICE, PRICE_REASON);
			return null;
		}
		BigInteger price = node.bigIntegerValue();
		if (!ProductRules.isValidPrice(price)) {
			errors.put(PRICE, PRICE_REASON);
			return null;
		}
		return ProductRules.toPrice(price);
	}

	private static ProductStatus readStatus(JsonNode node, Map<String, String> errors) {
		if (isText(node)) {
			for (ProductStatus status : ProductStatus.values()) {
				if (status.name().equals(node.textValue())) {
					return status;
				}
			}
		}
		errors.put(STATUS, STATUS_REASON);
		return null;
	}

	private static String readDescription(JsonNode node, Map<String, String> errors) {
		if (isMissing(node)) {
			return null;
		}
		if (!isText(node)) {
			errors.put(DESCRIPTION, DESCRIPTION_REASON);
			return null;
		}
		String description = node.textValue();
		if (ProductRules.isAbsent(description)) {
			return null;
		}
		if (!ProductRules.isValidDescription(description)) {
			errors.put(DESCRIPTION, DESCRIPTION_REASON);
			return null;
		}
		return description;
	}

	private static String readImageUrl(JsonNode node, Map<String, String> errors) {
		if (isMissing(node)) {
			return null;
		}
		if (!isText(node)) {
			errors.put(IMAGE_URL, IMAGE_URL_REASON);
			return null;
		}
		String imageUrl = ProductRules.trim(node.textValue());
		if (ProductRules.isAbsent(imageUrl)) {
			return null;
		}
		if (!ProductRules.isValidImageUrl(imageUrl)) {
			errors.put(IMAGE_URL, IMAGE_URL_REASON);
			return null;
		}
		return imageUrl;
	}

	private static boolean isMissing(JsonNode node) {
		return node == null || node.isNull();
	}

	private static boolean isText(JsonNode node) {
		return node != null && node.isTextual();
	}
}
