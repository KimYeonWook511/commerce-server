package com.commerce.common.redis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;

/**
 * Redis가 멈췄을 때 요청 스레드를 오래 잡지 않게 하는 두 설정이 실제 연결 팩토리에 들어가는지 본다.
 * 연결을 맺지 않으므로 Redis 없이 돈다.
 */
class RedisClientConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer())
		.withConfiguration(AutoConfigurations.of(RedisAutoConfiguration.class))
		.withUserConfiguration(RedisClientConfig.class);

	@DisplayName("명령 제한 시간은 application.yml의 200ms다")
	@Test
	void connectionFactory_usesConfiguredCommandTimeout() {
		runner.run(context -> {
			LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);

			assertThat(factory.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofMillis(200));
		});
	}

	@DisplayName("연결이 끊긴 동안에는 명령을 쌓지 않고 바로 실패시킨다")
	@Test
	void connectionFactory_rejectsCommandsWhileDisconnected() {
		runner.run(context -> {
			LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);

			assertThat(factory.getClientConfiguration().getClientOptions())
				.get()
				.extracting(ClientOptions::getDisconnectedBehavior)
				.isEqualTo(DisconnectedBehavior.REJECT_COMMANDS);
		});
	}
}
