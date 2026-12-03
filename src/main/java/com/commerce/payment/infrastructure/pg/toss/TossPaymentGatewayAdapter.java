package com.commerce.payment.infrastructure.pg.toss;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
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

	public TossPaymentGatewayAdapter(TossClient client, ObjectMapper objectMapper) {
		this.client = client;
		this.classifier = new TossResponseClassifier(objectMapper);
	}

	@Override
	public PgApproveResult approve(Payment payment, int amount) {
		TossExchange exchange = client.approve(payment.getPgPaymentKey(), payment.getPaymentNumber(), amount);
		logFailure("승인", "paymentNumber", payment.getPaymentNumber(), exchange);
		return classifier.approve(exchange);
	}

	@Override
	public PgLookupResult lookup(String pgPaymentKey, PgCallSource source) {
		TossExchange exchange = client.lookup(pgPaymentKey, source);
		logFailure("결제 조회", "pgPaymentKey", pgPaymentKey, exchange);
		return classifier.lookup(exchange);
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
