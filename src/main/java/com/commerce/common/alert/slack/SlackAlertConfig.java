package com.commerce.common.alert.slack;

import java.net.http.HttpClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(SlackAlertProperties.class)
public class SlackAlertConfig {

	@Bean
	public RestClient slackWebhookRestClient(SlackAlertProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(properties.timeout().connect())
			.version(HttpClient.Version.HTTP_1_1)
			.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(properties.timeout().read());
		return RestClient.builder()
			.requestFactory(requestFactory)
			.build();
	}

	@Bean
	public SlackWebhookClient slackWebhookClient(SlackAlertProperties properties) {
		return new SlackWebhookClient(slackWebhookRestClient(properties));
	}
}
