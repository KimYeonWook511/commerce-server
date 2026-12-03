package com.commerce.payment.presentation.http.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Getter;

@Getter
public class StartPaymentRequest {

	@NotNull(message = "주문 ID는 필수입니다")
	@Positive(message = "주문 ID는 양의 정수입니다")
	private Long orderId;

	/** 받는 값인지는 여기서 보지 않는다. 다른 값은 요청 형식 오류가 아니라 지원하지 않는 결제 방식이다 */
	@NotNull(message = "결제 방식은 필수입니다")
	private String provider;

}
