package com.commerce.payment.application.port.dto;

import com.commerce.payment.domain.PgRefundLookup;

/**
 * 환불 취소 조회의 결과. 호출 기록에 남기지 않는다.
 *
 * @param lookup       결제 취소 내역에서 이 환불에 대해 알아낸 것
 * @param pgCode       결제사가 준 오류 코드. 기록·알림용이며 분기에 쓰지 않는다. 없을 수 있다
 * @param authFailure  결제사가 시크릿 키 인증에 실패했다고 답했나
 * @param gatewayFault 서킷이 실패로 셀 답인가
 */
public record PgRefundLookupResult(
	PgRefundLookup lookup,
	String pgCode,
	boolean authFailure,
	boolean gatewayFault
) {
}
