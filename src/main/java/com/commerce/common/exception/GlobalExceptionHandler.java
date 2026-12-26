package com.commerce.common.exception;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;

import com.commerce.common.ApiResponse;
import com.commerce.common.alert.ServerErrorAlertFilter;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

	private HttpStatus statusOf(ErrorCode errorCode) {
		return ErrorCategoryHttpStatus.of(errorCode.getCategory());
	}

	private ResponseEntity<ApiResponse<Void>> internalError(
		String message, CommonErrorCode cause, Exception ex, HttpServletRequest request
	) {
		log.error("{} cause={}", message, cause.name(), ex);
		ServerErrorAlertFilter.markServerError(request, ex);
		return ResponseEntity.status(statusOf(cause))
			.body(ApiResponse.error(cause));
	}

	@ExceptionHandler(CustomException.class)
	public ResponseEntity<ApiResponse<Void>> handleCustomException(
		CustomException ex,
		HttpServletRequest request
	) {
		ErrorCode errorCode = ex.getErrorCode();
		// 503은 코드가 일부러 던지는 예상된 상황이다. 무엇이 죽었는지는 그것을 알아챈 자리가 WARN으로 남긴다.
		if (statusOf(errorCode).is5xxServerError()
			&& errorCode.getCategory() != ErrorCategory.UNAVAILABLE) {
			log.error("커스텀 예외 발생 code={} cause={}", errorCode.getCode(), errorCode, ex);
			ServerErrorAlertFilter.markServerError(request, ex);
		}
		return ResponseEntity.status(statusOf(errorCode))
			.body(ApiResponse.error(errorCode));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiResponse<Void>> handleException(
		Exception ex,
		HttpServletRequest request
	) {
		return internalError("처리되지 않은 예외 발생", CommonErrorCode.INTERNAL_ERROR, ex, request);
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiResponse<Map<String, String>>> handleMethodArgumentNotValidException(
		MethodArgumentNotValidException ex
	) {
		Map<String, String> errors = new LinkedHashMap<>();
		ex.getBindingResult().getFieldErrors()
			.forEach(error -> errors.put(error.getField(), error.getDefaultMessage()));
		return ResponseEntity.status(statusOf(CommonErrorCode.INVALID_REQUEST))
			.body(ApiResponse.error(CommonErrorCode.INVALID_REQUEST, errors));
	}

	@ExceptionHandler(InvalidRequestException.class)
	public ResponseEntity<ApiResponse<Map<String, String>>> handleInvalidRequestException(
		InvalidRequestException ex
	) {
		return ResponseEntity.status(statusOf(ex.getErrorCode()))
			.body(ApiResponse.error(ex.getErrorCode(), ex.getErrors()));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadableException(
		HttpMessageNotReadableException ex
	) {
		return ResponseEntity.status(statusOf(CommonErrorCode.INVALID_REQUEST))
			.body(ApiResponse.error(CommonErrorCode.INVALID_REQUEST));
	}

	@ExceptionHandler(OptimisticLockingFailureException.class)
	public ResponseEntity<ApiResponse<Void>> handleOptimisticLockingFailureException(
		OptimisticLockingFailureException ex
	) {
		log.warn("낙관적 락 충돌 발생: {}", ex.getMessage());
		return ResponseEntity.status(statusOf(CommonErrorCode.OPTIMISTIC_LOCK_CONFLICT))
			.body(ApiResponse.error(CommonErrorCode.OPTIMISTIC_LOCK_CONFLICT));
	}

	// 안전망: application 계층에서 catch 누락 시 fallback. 정상 흐름에서 도달하지 않는다.
	// 도달 시 코드 버그를 의미하므로 500으로 응답하고 stack trace를 기록한다.
	@ExceptionHandler(DataIntegrityViolationException.class)
	public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolationException(
		DataIntegrityViolationException ex,
		HttpServletRequest request
	) {
		return internalError("데이터 무결성 위반 (안전망)", CommonErrorCode.DATA_INTEGRITY_VIOLATION, ex, request);
	}

	// 락 대기 타임아웃과 데드락을 일반 DB 오류와 갈라 로그에 남긴다. 재고 복구가 주문 취소와 같은 트랜잭션에
	// 있어 그 경합이 길어지면 취소 전체가 롤백되는데, 섞여 있으면 그 실패가 쌓여도 알 수 없다.
	// 삼키지 않는다 — 구분해 남길 뿐이고 롤백은 그대로 일어난다.
	@ExceptionHandler(PessimisticLockingFailureException.class)
	public ResponseEntity<ApiResponse<Void>> handlePessimisticLockingFailureException(
		PessimisticLockingFailureException ex,
		HttpServletRequest request
	) {
		return internalError("락 획득 실패 (안전망)", CommonErrorCode.LOCK_ACQUISITION_FAILED, ex, request);
	}

	// 안전망: 위 구체 DAO 핸들러(DataIntegrityViolationException, OptimisticLockingFailureException,
	// PessimisticLockingFailureException)에 매칭되지 않는 모든 DAO 예외(BadSqlGrammarException 등)를 받는다.
	// stack trace 와 함께 500 으로 응답하고, 로그의 cause로 DAO 카테고리가 갈린다.
	@ExceptionHandler(DataAccessException.class)
	public ResponseEntity<ApiResponse<Void>> handleDataAccessException(
		DataAccessException ex,
		HttpServletRequest request
	) {
		return internalError("DAO 예외 (안전망)", CommonErrorCode.DATA_ACCESS_ERROR, ex, request);
	}
}
