package com.commerce.common.alert.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.slack.FakeSlackWebhook.ReceivedRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 알림 종류마다 가짜 webhook 서버를 하나씩 띄워, 알림이 어느 종류의 주소로 갔는지 본다. */
public final class FakeSlackChannels implements AutoCloseable {

	private static final ObjectMapper JSON = new ObjectMapper();

	private final Map<OpsAlertKind, FakeSlackWebhook> webhooks = new EnumMap<>(OpsAlertKind.class);
	private final Map<OpsAlertKind, String> urls = new EnumMap<>(OpsAlertKind.class);

	public FakeSlackChannels() throws IOException {
		for (OpsAlertKind kind : OpsAlertKind.values()) {
			FakeSlackWebhook webhook = new FakeSlackWebhook();
			webhooks.put(kind, webhook);
			urls.put(kind, webhook.url());
		}
	}

	public FakeSlackWebhook webhook(OpsAlertKind kind) {
		return webhooks.get(kind);
	}

	/** 모든 종류가 자기 가짜 서버의 주소를 가진 보내기 */
	public SlackAlertSender sender() {
		return senderWith(urls);
	}

	/** 한 종류의 주소만 바꾼 보내기 */
	public SlackAlertSender senderWithUrl(OpsAlertKind kind, String url) {
		Map<OpsAlertKind, String> changed = new EnumMap<>(urls);
		changed.put(kind, url);
		return senderWith(changed);
	}

	/** Slack의 답을 {@code read}만큼 기다리는 보내기. 테스트 제한 시간보다 길게 두면 답을 기다린 스레드가 테스트를 실패하게 한다 */
	public SlackAlertSender senderWithReadTimeout(Duration read) {
		SlackAlertProperties defaults = propertiesWith(urls);
		return senderWith(new SlackAlertProperties(defaults.webhooks(),
			new SlackAlertProperties.Timeout(defaults.timeout().connect(), read), false));
	}

	/** 그 종류의 주소만 요청을 정확히 하나 받았는지 보고 그 문구를 돌려준다 */
	public String onlyTextSentTo(OpsAlertKind expected) {
		webhooks.forEach((kind, webhook) ->
			assertThat(webhook.received()).as(kind.key()).hasSize(kind == expected ? 1 : 0));
		return textOf(webhooks.get(expected).received().get(0));
	}

	public void assertNothingSent() {
		webhooks.forEach((kind, webhook) -> assertThat(webhook.received()).as(kind.key()).isEmpty());
	}

	/** 요청 본문이 {@code text} 하나뿐인지 보고 그 값을 돌려준다 */
	public static String textOf(ReceivedRequest request) {
		try {
			JsonNode json = JSON.readTree(request.body());
			assertThat(json.size()).isEqualTo(1);
			return json.get("text").asText();
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Override
	public void close() {
		webhooks.values().forEach(FakeSlackWebhook::close);
	}

	private static SlackAlertSender senderWith(Map<OpsAlertKind, String> urls) {
		return senderWith(propertiesWith(urls));
	}

	private static SlackAlertSender senderWith(SlackAlertProperties properties) {
		return new SlackAlertSender(properties,
			new SlackWebhookClient(new SlackAlertConfig().slackWebhookRestClient(properties)));
	}

	/** 실제 설정 키로 묶어, 키와 종류가 어긋나면 알림이 다른 서버로 가게 한다 */
	static SlackAlertProperties propertiesWith(Map<OpsAlertKind, String> urls) {
		Map<String, Object> values = new HashMap<>();
		urls.forEach((kind, url) -> values.put("ops-alert.slack.webhooks." + kind.key(), url));
		return new Binder(new MapConfigurationPropertySource(values))
			.bindOrCreate("ops-alert.slack", SlackAlertProperties.class);
	}
}
