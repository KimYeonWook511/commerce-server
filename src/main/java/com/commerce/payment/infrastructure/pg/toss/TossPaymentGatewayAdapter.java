package com.commerce.payment.infrastructure.pg.toss;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.Payment;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * 토스페이먼츠 어댑터. 토스 전용 값은 이 패키지에서 끝나고 밖으로는 port 결과 타입만 나간다. 예외를 던지지 않는다.
 *
 * <p>요청 헤더와 응답 본문은 로그에 쓰지 않는다. 헤더에는 시크릿 키가, 본문에는 구매자 개인정보가 실린다.
 */
@Slf4j
@Component
public class TossPaymentGatewayAdapter implements PaymentGatewayPort {

	private final TossClient client;
	private final TossResponseClassifier classifier;
	private final TossCancelClassifier cancelClassifier;

	public TossPaymentGatewayAdapter(TossClient client, ObjectMapper objectMapper) {
		TossCallRecords records = new TossCallRecords(objectMapper);
		this.client = client;
		this.classifier = new TossResponseClassifier(records);
		this.cancelClassifier = new TossCancelClassifier(records);
	}

	@Override
	public PgApproveResult approve(Payment payment, long amount, PgCallSource source) {
		TossExchange exchange = client.approve(payment.getPgPaymentKey(), payment.getPaymentNumber(), amount, source);
		logFailure("승인", "paymentNumber", payment.getPaymentNumber(), exchange);
		return classifier.approve(exchange);
	}

	@Override
	public PgLookupResult lookup(String pgPaymentKey, PgCallSource source) {
		TossExchange exchange = client.lookup(pgPaymentKey, source);
		logFailure("결제 조회", "pgPaymentKey", pgPaymentKey, exchange);
		return classifier.lookup(exchange);
	}

	/**
	 * 취소 사유 맨 앞에 토스 멱등 키를 싣는다. 키가 맨 앞이라 길이 제한에 잘리지 않고, 토스가 사유를 보낸 그대로
	 * 돌려주므로 취소 내역에서 이 환불의 취소를 가르는 표시가 된다.
	 */
	@Override
	public PgCancelResult cancel(PgCancelRequest request, PgCallSource source) {
		String cancelReason = "[" + request.pgIdempotencyKey() + "] " + request.reason().name();
		TossExchange exchange = client.cancel(request.pgPaymentKey(), request.pgIdempotencyKey(), cancelReason,
			request.amount(), request.refundableAmount(), source);
		logFailure("환불 취소", "pgIdempotencyKey", request.pgIdempotencyKey(), exchange);
		PgCancelResult result = cancelClassifier.cancel(exchange, request.refundKey(), request.amount());
		if (result.pgCode() != null && !TossCancelClassifier.isDocumented(result.pgCode())) {
			log.error("토스 문서에 없는 환불 취소 오류 코드 pgIdempotencyKey={} httpStatus={} code={}",
				request.pgIdempotencyKey(), exchange.httpStatus(), result.pgCode());
		}
		return result;
	}

	@Override
	public PgRefundLookupResult findRefundCancel(
		String pgPaymentKey,
		String refundKey,
		long refundAmount,
		PgCallSource source
	) {
		TossExchange exchange = client.lookupForRefund(pgPaymentKey, source);
		logFailure("환불 취소 조회", "refundKey", refundKey, exchange);
		return cancelClassifier.findRefundCancel(exchange, refundKey, refundAmount);
	}

	private void logFailure(String call, String idName, String id, TossExchange exchange) {
		if (!exchange.responded()) {
			log.warn("토스 {} 응답 없음 {}={} errorType={} exceptionType={}",
				call, idName, id, exchange.errorType(), exchange.exceptionType());
			return;
		}
		if (exchange.httpStatus() / 100 != 2) {
			log.warn("토스 {} 오류 응답 {}={} httpStatus={}", call, idName, id, exchange.httpStatus());
		}
	}
}
