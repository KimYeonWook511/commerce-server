package com.commerce.common.time;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 판정에 쓰는 시각을 읽는 시계. 빈으로 두어 테스트가 경계 시각을 정확히 만들 수 있게 한다 */
@Configuration
public class ClockConfig {

	@Bean
	public Clock clock() {
		return Clock.systemDefaultZone();
	}
}
