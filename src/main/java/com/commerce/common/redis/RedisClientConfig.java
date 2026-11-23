package com.commerce.common.redis;

import org.springframework.boot.autoconfigure.data.redis.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.lettuce.core.ClientOptions.DisconnectedBehavior;

@Configuration
public class RedisClientConfig {

	/**
	 * 연결이 끊긴 동안 명령을 쌓아 두지 않고 바로 실패시킨다. 쌓아 두면 요청 스레드가 명령 제한 시간까지
	 * 묶이는데, 끊긴 것을 이미 아는 상태라 기다려도 얻을 것이 없다. 재연결은 뒤에서 계속 시도한다.
	 */
	@Bean
	public LettuceClientOptionsBuilderCustomizer rejectCommandsWhileDisconnected() {
		return builder -> builder.disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS);
	}
}
