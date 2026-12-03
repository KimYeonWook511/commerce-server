package com.commerce.payment.presentation.http.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Getter;

@Getter
public class ApprovePaymentRequest {

	/** 결제창 인증 뒤 결제사가 준 결제 키. 결제사가 정한 최대 길이까지만 받는다 */
	@NotEmpty(message = "결제 키는 필수입니다")
	@Size(max = 200, message = "결제 키는 200자 이하입니다")
	private String paymentKey;

	/** 결제창 금액 */
	@NotNull(message = "결제 금액은 필수입니다")
	@Positive(message = "결제 금액은 양의 정수입니다")
	private Integer amount;

}
