package com.commerce.payment.application.port.dto;

import com.commerce.payment.domain.PgCancelAnswer;

/**
 * 환불 취소 호출의 결과.
 *
 * @param answer       결제사 답의 뜻
 * @param pgCode       결제사가 준 오류 코드. 기록·알림용이며 분기에 쓰지 않는다. 없을 수 있다
 * @param pgMessage    결제사 오류 응답의 문구. 환불 거절 사유로 남긴다. 없을 수 있다
 * @param authFailure  결제사가 시크릿 키 인증에 실패했다고 답했나
 * @param gatewayFault 서킷이 실패로 셀 답인가
 * @param callRecord   호출 기록에 담을 값
 */
public record PgCancelResult(
	PgCancelAnswer answer,
	String pgCode,
	String pgMessage,
	boolean authFailure,
	boolean gatewayFault,
	PgCallRecord callRecord
) {
}
