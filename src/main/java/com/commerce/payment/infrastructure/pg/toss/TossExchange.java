package com.commerce.payment.infrastructure.pg.toss;

import com.commerce.payment.domain.PgErrorType;

/**
 * 토스를 한 번 부르고 돌아온 것. 본문은 해석하지 않은 문자열 그대로 나른다.
 *
 * @param errorType     응답을 받았으면 {@code NONE}·{@code HTTP}, 못 받았으면 {@code CONNECT}·{@code TIMEOUT}
 * @param httpStatus    응답을 받았을 때만 있다
 * @param body          응답 본문. 응답을 못 받았으면 없다
 * @param exceptionType 응답을 못 받았을 때 그 예외의 종류. 예외 메시지와 stack에는 응답 조각이 실릴 수 있어 종류만 나른다
 */
record TossExchange(
	PgErrorType errorType,
	Integer httpStatus,
	String body,
	String exceptionType
) {

	private static final int TOO_MANY_REQUESTS = 429;

	static TossExchange responded(int httpStatus, String body) {
		PgErrorType errorType = httpStatus / 100 == 2 ? PgErrorType.NONE : PgErrorType.HTTP;
		return new TossExchange(errorType, httpStatus, body, null);
	}

	static TossExchange notResponded(PgErrorType errorType, String exceptionType) {
		return new TossExchange(errorType, null, null, exceptionType);
	}

	boolean responded() {
		return httpStatus != null;
	}

	boolean successful() {
		return responded() && httpStatus / 100 == 2;
	}

	/** 서킷이 실패로 셀 답인가. 토스가 멈춘 신호인 연결 실패, 읽기 시간 초과, 429, 5xx다 */
	boolean gatewayFault() {
		return !responded() || httpStatus == TOO_MANY_REQUESTS || httpStatus >= 500;
	}
}
