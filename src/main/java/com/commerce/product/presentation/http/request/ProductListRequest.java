package com.commerce.product.presentation.http.request;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

import com.commerce.common.exception.InvalidRequestException;
import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.domain.ProductRules;
import com.commerce.product.domain.ProductSort;

/**
 * 상품 목록의 검색어·정렬·페이지 번호를 문자열로 받아 읽는다. 틀린 값은 모두 모아 한 번에 거부한다.
 * 한 페이지의 개수는 요청으로 바꿀 수 없어 읽지 않는다.
 */
public final class ProductListRequest {

	private static final int KEYWORD_MAX_LENGTH = 50;

	private static final String KEYWORD = "keyword";
	private static final String SORT = "sort";
	private static final String PAGE = "page";

	private static final String KEYWORD_REASON = "검색어는 앞뒤 공백을 떼고 " + KEYWORD_MAX_LENGTH + "자 이하여야 합니다";
	private static final String SORT_REASON = "정렬은 LATEST, PRICE_ASC, PRICE_DESC 중 하나여야 합니다";
	private static final String PAGE_REASON = "페이지 번호는 1 이상인 정수여야 합니다";

	private ProductListRequest() {
	}

	/** 값이 없는 매개변수는 null로 받는다 */
	public static ProductListQuery read(String keyword, String sort, String page) {
		Map<String, String> errors = new LinkedHashMap<>();
		String readKeyword = readKeyword(keyword, errors);
		ProductSort readSort = readSort(sort, errors);
		BigInteger readPage = readPage(page, errors);
		if (!errors.isEmpty()) {
			throw new InvalidRequestException(errors);
		}

		return ProductListQuery.builder()
			.keyword(readKeyword)
			.sort(readSort)
			.page(readPage)
			.build();
	}

	/** 다듬어 비면 검색하지 않는다 */
	private static String readKeyword(String value, Map<String, String> errors) {
		String keyword = ProductRules.trim(value);
		if (keyword == null || keyword.isEmpty()) {
			return null;
		}
		if (keyword.length() > KEYWORD_MAX_LENGTH) {
			errors.put(KEYWORD, KEYWORD_REASON);
			return null;
		}
		return keyword;
	}

	private static ProductSort readSort(String value, Map<String, String> errors) {
		if (value == null) {
			return ProductSort.LATEST;
		}
		for (ProductSort sort : ProductSort.values()) {
			if (sort.name().equals(value)) {
				return sort;
			}
		}
		errors.put(SORT, SORT_REASON);
		return null;
	}

	/** 64비트를 넘는 페이지 번호도 거부하지 않는다 */
	private static BigInteger readPage(String value, Map<String, String> errors) {
		if (value == null) {
			return BigInteger.ONE;
		}
		if (value.isEmpty() || !isAsciiDigits(value)) {
			errors.put(PAGE, PAGE_REASON);
			return null;
		}
		BigInteger page = new BigInteger(value);
		if (page.signum() < 1) {
			errors.put(PAGE, PAGE_REASON);
			return null;
		}
		return page;
	}

	private static boolean isAsciiDigits(String value) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}
}
