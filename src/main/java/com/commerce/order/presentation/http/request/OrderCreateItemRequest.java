package com.commerce.order.presentation.http.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Getter;

@Getter
public class OrderCreateItemRequest {

	@NotNull(message = "상품 ID는 필수입니다")
	@Positive(message = "상품 ID는 양수여야 합니다")
	@JsonDeserialize(using = IntegerTokenDeserializers.ForLong.class)
	private Long productId;

	@NotNull(message = "수량은 필수입니다")
	@Min(value = 1, message = "수량은 1 이상이어야 합니다")
	@Max(value = 99, message = "수량은 99 이하여야 합니다")
	@JsonDeserialize(using = IntegerTokenDeserializers.ForInteger.class)
	private Integer quantity;
}
