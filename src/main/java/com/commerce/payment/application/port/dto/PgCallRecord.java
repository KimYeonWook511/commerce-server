package com.commerce.payment.application.port.dto;

import com.commerce.payment.domain.PgErrorType;

/**
 * 호출 기록 행을 채울 값. 응답 원본은 담지 않는다. 결제 응답에는 구매자 휴대폰 번호·계좌번호 같은 개인정보가
 * 실려 오고, 호출 기록은 쌓기만 하는 행이라 나중에 지우기 어렵다.
 *
 * @param errorType       그 호출에 무슨 일이 있었나
 * @param resultCode      결제사가 준 결제 상태나 오류 코드. 응답을 못 받았으면 없다
 * @param httpStatus      응답의 HTTP 상태
 * @param allowedResponse 응답에서 허용한 필드만 담은 JSON. 본문을 읽지 못하면 HTTP 상태와 본문 길이, 응답이
 *                        없으면 그 구분 값만 담는다
 */
public record PgCallRecord(
	PgErrorType errorType,
	String resultCode,
	Integer httpStatus,
	String allowedResponse
) {
}
