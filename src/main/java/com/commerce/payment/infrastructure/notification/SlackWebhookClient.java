package com.commerce.payment.infrastructure.notification;

import java.net.URI;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Slack Incoming Webhook 주소로 {@code {"text": ...}}를 보낸다. 다시 보내지 않는다.
 *
 * <p>실패는 주소를 뺀 {@link SlackWebhookException}으로 바꿔 던진다. 주소는 그 자체로 채널에 글을 올릴 수 있는
 * 비밀값인데, {@link RestClient}의 연결 실패 예외는 메시지에 요청 주소를 싣는다.
 */
public class SlackWebhookClient {

	private static final ObjectMapper JSON = new ObjectMapper();
	// 원인 사슬이 A→B→A처럼 돌아도 부른 스레드가 멈추지 않게 한다.
	private static final int MAX_CAUSE_DEPTH = 16;

	private final RestClient restClient;

	public SlackWebhookClient(RestClient restClient) {
		this.restClient = restClient;
	}

	void send(String alertKey, String webhookUrl, String text) {
		String body = JSON.createObjectNode().put("text", text).toString();
		HttpStatusCode status;
		try {
			status = restClient.post()
				.uri(URI.create(webhookUrl))
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.exchange((request, response) -> response.getStatusCode());
		} catch (IllegalArgumentException ex) {
			throw new SlackWebhookException("Slack 전송 실패 key=" + alertKey + " 주소 형식 오류");
		} catch (RestClientException ex) {
			throw new SlackWebhookException(
				"Slack 전송 실패 key=" + alertKey + " cause=" + innermostCauseName(ex));
		}
		if (!status.is2xxSuccessful()) {
			throw new SlackWebhookException("Slack 전송 실패 key=" + alertKey + " status=" + status.value());
		}
	}

	private static String innermostCauseName(Throwable ex) {
		Throwable cause = ex;
		for (int depth = 0; depth < MAX_CAUSE_DEPTH && cause.getCause() != null && cause.getCause() != cause; depth++) {
			cause = cause.getCause();
		}
		return cause.getClass().getSimpleName();
	}
}
