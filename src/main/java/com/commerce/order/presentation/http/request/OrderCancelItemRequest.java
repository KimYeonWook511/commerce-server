package com.commerce.order.presentation.http.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Getter;

@Getter
public class OrderCancelItemRequest {

	@NotNull(message = "주문 상품 ID는 필수입니다")
	@Positive(message = "주문 상품 ID는 양수여야 합니다")
	@JsonDeserialize(using = IntegerTokenDeserializers.ForLong.class)
	private Long orderItemId;

	/** 1보다 작은 수량은 여기서 거르지 않는다. 주문을 확인한 뒤 주문이 잘못된 취소 줄로 판정한다 */
	@NotNull(message = "취소 수량은 필수입니다")
	@JsonDeserialize(using = IntegerTokenDeserializers.ForInteger.class)
	private Integer quantity;
}
