package com.commerce.payment.presentation.http;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.ApiResponse;
import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.security.Role;
import com.commerce.common.security.annotation.RequireRole;
import com.commerce.payment.application.dto.RefundRetryResult;
import com.commerce.payment.application.dto.ReviewRefundPageResult;
import com.commerce.payment.application.usecase.GetReviewRefundsUseCase;
import com.commerce.payment.application.usecase.RetryRefundUseCase;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/refunds")
public class AdminRefundController {

	private final GetReviewRefundsUseCase getReviewRefundsUseCase;
	private final RetryRefundUseCase retryRefundUseCase;

	@GetMapping
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<ReviewRefundPageResult>> getReviewRefunds(
		@RequestParam(required = false) String page
	) {
		long pageNumber = page == null ? 1 : positiveNumber(page);
		return ResponseEntity.ok(ApiResponse.of(getReviewRefundsUseCase.get(pageNumber)));
	}

	/** 완료되지 않았어도 200으로 환불의 지금 상태와 이번에 정해진 이유를 돌려준다 */
	@PostMapping("/{refundId}/retry")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<RefundRetryResult>> retryRefund(@PathVariable String refundId) {
		return ResponseEntity.ok(ApiResponse.of(retryRefundUseCase.retry(positiveNumber(refundId))));
	}

	/**
	 * 번호를 문자열로 받아 직접 읽는다. 숫자 타입으로 받으면 숫자가 아닌 값이 변환 실패로 서버 오류가 된다.
	 */
	private static long positiveNumber(String value) {
		long parsed;
		try {
			parsed = Long.parseLong(value);
		} catch (NumberFormatException ex) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
		if (parsed < 1) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
		return parsed;
	}
}
