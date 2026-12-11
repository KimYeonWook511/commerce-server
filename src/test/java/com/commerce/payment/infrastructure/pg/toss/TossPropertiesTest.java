package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class TossPropertiesTest {

	/** 형식만 흉내 낸 가짜 키 */
	private static final String FAKE_SECRET_KEY = "test_sk_FakeSecretForToString01";

	@DisplayName("설정을 문자열로 찍어도 시크릿 키가 나오지 않는다")
	@Test
	void toString_doesNotRevealSecretKey() {
		TossProperties properties = new TossProperties(FAKE_SECRET_KEY, "https://api.tosspayments.com",
			new TossProperties.Timeout(Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(5),
				Duration.ofSeconds(65)));

		assertThat(properties.toString()).doesNotContain(FAKE_SECRET_KEY).contains("secretKey=***");
	}

	@DisplayName("시크릿 키가 비어 있으면 서버가 뜨지 않는다")
	@Test
	void startup_whenSecretKeyBlank_fails() {
		new ApplicationContextRunner()
			.withUserConfiguration(TossClientConfig.class)
			.withPropertyValues("payment.pg.toss.secret-key=")
			.run(context -> {
				assertThat(context).hasFailed();
				assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("secretKey");
			});
	}

	@DisplayName("읽기 제한 시간 기본값은 회원 요청 10초, 결제 대사 5초, 환불 배치 65초이고 연결은 3초다")
	@Test
	void timeout_defaults() {
		new ApplicationContextRunner()
			.withUserConfiguration(TossClientConfig.class)
			.withPropertyValues("payment.pg.toss.secret-key=" + FAKE_SECRET_KEY)
			.run(context -> {
				TossProperties.Timeout timeout = context.getBean(TossProperties.class).timeout();
				assertThat(timeout.connect()).isEqualTo(Duration.ofSeconds(3));
				assertThat(timeout.read()).isEqualTo(Duration.ofSeconds(10));
				assertThat(timeout.batchRead()).isEqualTo(Duration.ofSeconds(5));
				assertThat(timeout.refundBatchRead()).isEqualTo(Duration.ofSeconds(65));
			});
	}
}
