package com.commerce.order.application.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.commerce.order.domain.OrderPaymentDeadline;

/** 주문 도메인 정책을 운영 설정에서 읽은 값으로 빈 등록한다 */
@Configuration
public class OrderPolicyConfig {

	@Bean
	public OrderPaymentDeadline orderPaymentDeadline(
		@Value("${order.expiration.minutes:60}") long expirationMinutes
	) {
		return new OrderPaymentDeadline(Duration.ofMinutes(expirationMinutes));
	}
}
