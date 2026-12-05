package com.commerce.payment.infrastructure.notification;

import java.net.http.HttpClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(SlackNotificationProperties.class)
public class SlackNotificationConfig {

	@Bean
	public RestClient slackWebhookRestClient(SlackNotificationProperties properties) {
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
	public SlackWebhookClient slackWebhookClient(SlackNotificationProperties properties) {
		return new SlackWebhookClient(slackWebhookRestClient(properties));
	}
}
