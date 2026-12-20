package com.commerce.payment.infrastructure.pg.toss;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;

import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.domain.PgErrorType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 토스를 실제로 부르는 자리. 요청을 만들어 보내고 돌아온 것을 그대로 나르며 예외를 밖으로 던지지 않는다.
 *
 * <p>저절로 다시 보내지 않는다. {@code java.net.http.HttpClient}를 쓰는 {@link JdkClientHttpRequestFactory}로
 * 부른다. JDK {@code HttpURLConnection}은 끊긴 keep-alive 연결에서 POST를 한 번 다시 보낼 수 있어, 호출 기록에
 * 남지 않은 요청이 나간다.
 */
public class TossClient {

	private static final String CONFIRM_PATH = "/v1/payments/confirm";
	private static final String LOOKUP_PATH = "/v1/payments/{paymentKey}";
	private static final String CANCEL_PATH = "/v1/payments/{paymentKey}/cancel";
	private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private static final ObjectMapper JSON = new ObjectMapper();

	private final RestClient memberRequestClient;
	private final RestClient batchClient;
	private final RestClient refundBatchClient;
	private final String authorization;

	public TossClient(TossProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(properties.timeout().connect())
			.version(HttpClient.Version.HTTP_1_1)
			.build();
		this.memberRequestClient = restClient(httpClient, properties.baseUrl(), properties.timeout().read());
		this.batchClient = restClient(httpClient, properties.baseUrl(), properties.timeout().batchRead());
		this.refundBatchClient = restClient(httpClient, properties.baseUrl(), properties.timeout().refundBatchRead());
		this.authorization = basicAuthorization(properties.secretKey());
	}

	/**
	 * 승인을 요청한다. 멱등키를 결제 번호로 두어, 전송 중 같은 요청이 두 번 닿아도 토스가 하나로 받는다.
	 */
	TossExchange approve(String pgPaymentKey, String paymentNumber, long amount, PgCallSource source) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("paymentKey", pgPaymentKey);
		body.put("orderId", paymentNumber);
		body.put("amount", amount);

		return call(() -> paymentClient(source).post()
			.uri(CONFIRM_PATH)
			.header(HttpHeaders.AUTHORIZATION, authorization)
			.header(IDEMPOTENCY_KEY_HEADER, paymentNumber)
			.contentType(MediaType.APPLICATION_JSON)
			.body(toJson(body))
			.exchange((request, response) -> TossExchange.responded(
				response.getStatusCode().value(),
				StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8))));
	}

	TossExchange lookup(String pgPaymentKey, PgCallSource source) {
		return call(() -> paymentClient(source).get()
			.uri(LOOKUP_PATH, pgPaymentKey)
			.header(HttpHeaders.AUTHORIZATION, authorization)
			.exchange((request, response) -> TossExchange.responded(
				response.getStatusCode().value(),
				StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8))));
	}

	/**
	 * 환불 하나를 취소한다. 잔액 확인 값({@code refundableAmount})은 있을 때만 싣는다. 자동 흐름은 싣지 않는다. 조회 없이
	 * 보내 잔액을 서버가 계산해야 하는데, 결과를 모르는 환불 하나가 있으면 계산이 어긋나 같은 결제의 다른 환불이 모두
	 * 거절된다.
	 */
	TossExchange cancel(String pgPaymentKey, String pgIdempotencyKey, String cancelReason, long cancelAmount,
		Long refundableAmount, PgCallSource source) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("cancelReason", cancelReason);
		body.put("cancelAmount", cancelAmount);
		if (refundableAmount != null) {
			body.put("refundableAmount", refundableAmount);
		}

		return call(() -> refundClient(source).post()
			.uri(CANCEL_PATH, pgPaymentKey)
			.header(HttpHeaders.AUTHORIZATION, authorization)
			.header(IDEMPOTENCY_KEY_HEADER, pgIdempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.body(toJson(body))
			.exchange((request, response) -> TossExchange.responded(
				response.getStatusCode().value(),
				StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8))));
	}

	/** 환불 취소 내역을 보려고 결제를 조회한다. 결제 대사의 조회와 읽기 제한 시간만 다르다 */
	TossExchange lookupForRefund(String pgPaymentKey, PgCallSource source) {
		return call(() -> refundClient(source).get()
			.uri(LOOKUP_PATH, pgPaymentKey)
			.header(HttpHeaders.AUTHORIZATION, authorization)
			.exchange((request, response) -> TossExchange.responded(
				response.getStatusCode().value(),
				StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8))));
	}

	private RestClient paymentClient(PgCallSource source) {
		return source == PgCallSource.BATCH ? batchClient : memberRequestClient;
	}

	private RestClient refundClient(PgCallSource source) {
		return source == PgCallSource.BATCH ? refundBatchClient : memberRequestClient;
	}

	private TossExchange call(Exchange exchange) {
		try {
			return exchange.run();
		} catch (RuntimeException ex) {
			Throwable cause = ex.getCause() == null ? ex : ex.getCause();
			return TossExchange.notResponded(classify(ex), cause.getClass().getSimpleName());
		}
	}

	/**
	 * 연결이 안 된 것만 연결 실패로 둔다. 그 밖은 요청이 나갔는지 모르므로 응답을 못 읽은 쪽이다.
	 */
	private static PgErrorType classify(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof HttpConnectTimeoutException
				|| cause instanceof ConnectException
				|| cause instanceof UnknownHostException
				|| cause instanceof NoRouteToHostException) {
				return PgErrorType.CONNECT;
			}
		}
		return PgErrorType.TIMEOUT;
	}

	private static RestClient restClient(HttpClient httpClient, String baseUrl, Duration readTimeout) {
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(readTimeout);
		return RestClient.builder()
			.baseUrl(baseUrl)
			.requestFactory(requestFactory)
			.build();
	}

	private static String basicAuthorization(String secretKey) {
		String credentials = (secretKey == null ? "" : secretKey) + ":";
		return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
	}

	/** 길이를 알 수 있게 미리 직렬화한다. 그래야 본문이 chunked가 아니라 {@code Content-Length}로 나간다 */
	private static String toJson(Map<String, Object> body) {
		try {
			return JSON.writeValueAsString(body);
		} catch (JsonProcessingException ex) {
			throw new IllegalStateException("요청 본문을 만들지 못했다", ex);
		}
	}

	@FunctionalInterface
	private interface Exchange {
		TossExchange run();
	}
}
