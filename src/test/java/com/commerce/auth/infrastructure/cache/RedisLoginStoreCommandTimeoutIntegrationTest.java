package com.commerce.auth.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.application.port.vo.LoginRotation.Outcome;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.time.ClockConfig;
import com.commerce.support.TestcontainersSupport;

/** 10초 판정의 보류 쪽 폭이 숫자가 아니라 Redis 명령 제한 시간 설정을 따라가는지, 그 설정을 바꿔 띄워 본다 */
@SpringBootTest(
	classes = {RedisLoginStore.class, ClockConfig.class},
	properties = "spring.data.redis.timeout=500ms"
)
@ImportAutoConfiguration(RedisAutoConfiguration.class)
@Tag("docker")
class RedisLoginStoreCommandTimeoutIntegrationTest {

	private static final Instant SENT_AT = Instant.parse("2026-12-04T00:00:00Z");

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerRedis(registry);
	}

	@Autowired
	private RedisLoginStore loginStore;

	@MockitoBean
	private Clock clock;

	@MockitoBean
	private SustainedFailureAlert sustainedFailureAlert;

	@DisplayName("제한 시간이 500ms면 바로 직전 토큰은 교체를 보낸 때부터 10,499ms면 보류, 10,500ms면 끝냄이다")
	@Test
	void rotate_previousToken_boundaryFollowsCommandTimeout() {
		// given
		String sid = UUID.randomUUID().toString();
		Instant exp = Instant.now().plus(Duration.ofDays(7)).truncatedTo(ChronoUnit.SECONDS);
		loginStore.create(sid, "a", exp);
		given(clock.instant()).willReturn(SENT_AT);
		loginStore.rotate(sid, "a", "b", SENT_AT, exp);

		// when
		LoginRotation justBefore = loginStore.rotate(sid, "a", "c", SENT_AT.plusMillis(10_499), exp);
		LoginRotation atBoundary = loginStore.rotate(sid, "a", "d", SENT_AT.plusMillis(10_500), exp);

		// then
		assertThat(justBefore.outcome()).isEqualTo(Outcome.HELD);
		assertThat(atBoundary).isEqualTo(LoginRotation.ended(10_000L));
	}
}
