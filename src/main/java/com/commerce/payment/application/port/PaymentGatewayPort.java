package com.commerce.payment.application.port;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.Payment;

/**
 * 결제사에 승인·환불 취소를 요청하고 결제 키로 결제를 조회하는 유일한 통로.
 *
 * <p>구현체는 예외를 던지지 않는다. 시간 초과도 서버 오류도 읽지 못한 응답도 정해진 갈래로 접어 돌려준다.
 */
public interface PaymentGatewayPort {

	/**
	 * 승인을 요청한다. 저절로 다시 보내지 않는다.
	 *
	 * @param payment 결제사 결제 키가 담긴 시도
	 * @param amount  승인을 요청할 금액
	 * @param source  부르는 자리. 읽기 제한 시간이 이 값으로 갈린다
	 */
	PgApproveResult approve(Payment payment, long amount, PgCallSource source);

	/**
	 * 결제 키로 결제를 조회한다. 부르는 자리를 받는 것은 읽기 제한 시간이 진입점마다 다르기 때문이다.
	 */
	PgLookupResult lookup(String pgPaymentKey, PgCallSource source);

	/**
	 * 환불 하나를 결제사 취소로 보낸다. 저절로 다시 보내지 않는다. 답에서 이 환불의 결제사 취소를 가르는 일은
	 * 구현체가 끝내고 뜻으로 돌려준다.
	 */
	PgCancelResult cancel(PgCancelRequest request, PgCallSource source);

	/**
	 * 결제 키로 결제를 조회해 그 취소 내역에서 이 환불의 결제사 취소를 가른다.
	 *
	 * @param refundKey    이 환불의 환불 키
	 * @param refundAmount 이 환불의 금액
	 */
	PgRefundLookupResult findRefundCancel(String pgPaymentKey, String refundKey, long refundAmount, PgCallSource source);
}
