package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TossPropertiesTest {

	/** 형식만 흉내 낸 가짜 키 */
	private static final String FAKE_SECRET_KEY = "test_sk_FakeSecretForToString01";

	@DisplayName("설정을 문자열로 찍어도 시크릿 키가 나오지 않는다")
	@Test
	void toString_doesNotRevealSecretKey() {
		TossProperties properties = new TossProperties(FAKE_SECRET_KEY, "https://api.tosspayments.com",
			new TossProperties.Timeout(Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(5)));

		assertThat(properties.toString()).doesNotContain(FAKE_SECRET_KEY).contains("secretKey=***");
	}
}
