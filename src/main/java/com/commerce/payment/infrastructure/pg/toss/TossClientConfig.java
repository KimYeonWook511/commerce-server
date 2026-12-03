package com.commerce.payment.infrastructure.pg.toss;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(TossProperties.class)
public class TossClientConfig {

	@Bean
	public TossClient tossClient(TossProperties properties) {
		return new TossClient(properties);
	}
}
