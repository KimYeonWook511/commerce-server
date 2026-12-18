package com.commerce.order.presentation.http.request;

import java.util.List;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.Getter;

@Getter
public class OrderCreateRequest {

	@Valid
	@NotEmpty(message = "주문 상품은 최소 1개 이상이어야 합니다")
	private List<@NotNull(message = "주문 상품은 비어 있을 수 없습니다") OrderCreateItemRequest> items;

	/** 주문서에서 본 합계. 주문 금액보다 넓은 64비트로 받아, int를 넘는 값도 금액 비교까지 간다 */
	@NotNull(message = "본 금액은 필수입니다")
	@Positive(message = "본 금액은 양수여야 합니다")
	@JsonDeserialize(using = IntegerTokenDeserializers.ForLong.class)
	private Long expectedAmount;

	/**
	 * 문자열로 받아 이름이 정확히 같은 값만 통과시킨다. enum으로 받으면 숫자를 순번으로 바꿔 받는다.
	 */
	@NotNull(message = "주문 경로는 필수입니다")
	@Pattern(regexp = "CART|DIRECT", message = "주문 경로는 CART 또는 DIRECT입니다")
	private String orderSource;
}
