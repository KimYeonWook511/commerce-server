package com.commerce.auth.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.application.port.vo.LoginRotation.Outcome;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.time.ClockConfig;
import com.commerce.support.TestcontainersSupport;

/**
 * 실제 Redis에서 로그인 키의 값·만료 시각과 재발급 판정을 본다. 판정 시각은 {@link Clock}을 옮겨 주고 실제로 기다리지 않는다.
 * 명령 제한 시간은 application.yml의 200ms다.
 */
@SpringBootTest(classes = {RedisLoginStore.class, ClockConfig.class})
@ImportAutoConfiguration(RedisAutoConfiguration.class)
@Tag("docker")
class RedisLoginStoreIntegrationTest {

	private static final Instant SENT_AT = Instant.parse("2026-12-04T00:00:00Z");
	private static final Instant ACCEPTED_AT = SENT_AT.plusMillis(200);

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerRedis(registry);
	}

	@Autowired
	private RedisLoginStore loginStore;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private Clock clock;

	@MockitoBean
	private SustainedFailureAlert sustainedFailureAlert;

	@DisplayName("create 직후 키에는 토큰 번호만 있고 만료 시각이 exp다")
	@Test
	void create_setsJtiAndExpiresAtExp() {
		// given
		String sid = newSid();
		Instant exp = futureExp(0);

		// when
		loginStore.create(sid, "a", exp);

		// then
		assertThat(hash(sid)).containsExactly(Map.entry("jti", "a"));
		assertThat(expireTimeMillis(sid)).isEqualTo(exp.toEpochMilli());
	}

	@DisplayName("같은 인자로 두 번 부른 rotate는 둘 다 교체이고 키는 최신이 b, 직전이 a이며 만료 시각이 새 exp다")
	@Test
	void rotate_whenRepeatedWithSameArgs_rotatesBothAndMovesExpiry() {
		// given
		String sid = newSid();
		loginStore.create(sid, "a", futureExp(0));
		Instant newExp = futureExp(60);
		given(clock.instant()).willReturn(SENT_AT);

		// when
		LoginRotation first = loginStore.rotate(sid, "a", "b", SENT_AT, newExp);
		LoginRotation second = loginStore.rotate(sid, "a", "b", SENT_AT, newExp);

		// then
		assertThat(first.outcome()).isEqualTo(Outcome.ROTATED);
		assertThat(second.outcome()).isEqualTo(Outcome.ROTATED);
		assertThat(hash(sid)).containsOnly(
			Map.entry("jti", "b"),
			Map.entry("preJti", "a"),
			Map.entry("rotatedAt", String.valueOf(ACCEPTED_AT.toEpochMilli()))
		);
		assertThat(expireTimeMillis(sid)).isEqualTo(newExp.toEpochMilli());
	}

	@DisplayName("교체 뒤 10초 안에 닿은 바로 직전 토큰의 rotate는 보류이고 키와 만료 시각이 그대로다")
	@Test
	void rotate_whenPreviousTokenArrivesWithinTenSeconds_holdsAndKeepsKey() {
		// given
		String sid = newSid();
		loginStore.create(sid, "a", futureExp(0));
		Instant rotatedExp = futureExp(60);
		given(clock.instant()).willReturn(SENT_AT);
		loginStore.rotate(sid, "a", "b", SENT_AT, rotatedExp);
		Map<Object, Object> before = hash(sid);

		// when
		LoginRotation result = loginStore.rotate(sid, "a", "c", ACCEPTED_AT.plusMillis(5_000), futureExp(120));

		// then
		assertThat(result.outcome()).isEqualTo(Outcome.HELD);
		assertThat(hash(sid)).isEqualTo(before);
		assertThat(expireTimeMillis(sid)).isEqualTo(rotatedExp.toEpochMilli());
	}

	@DisplayName("키가 없는 로그인의 rotate는 보류이고 키를 만들지 않는다")
	@Test
	void rotate_whenLoginMissing_holdsWithoutCreatingKey() {
		// given
		String sid = newSid();
		given(clock.instant()).willReturn(SENT_AT);

		// when
		LoginRotation result = loginStore.rotate(sid, "a", "b", SENT_AT, futureExp(0));

		// then
		assertThat(result.outcome()).isEqualTo(Outcome.HELD);
		assertThat(redisTemplate.hasKey(key(sid))).isFalse();
	}

	@DisplayName("바로 직전 토큰은 받아들인 때부터 9,999ms면 보류, 10,000ms면 끝냄이고 지난 시간을 돌려주며 키가 없다")
	@Test
	void rotate_previousToken_boundaryFromAcceptedAt() {
		// given
		String sid = rotatedLogin();

		// when
		LoginRotation justBefore = loginStore.rotate(sid, "a", "c", ACCEPTED_AT.plusMillis(9_999), futureExp(0));
		LoginRotation atBoundary = loginStore.rotate(sid, "a", "d", ACCEPTED_AT.plusMillis(10_000), futureExp(0));

		// then
		assertThat(justBefore.outcome()).isEqualTo(Outcome.HELD);
		assertThat(atBoundary).isEqualTo(LoginRotation.ended(10_000L));
		assertThat(redisTemplate.hasKey(key(sid))).isFalse();
	}

	@DisplayName("바로 직전 토큰은 교체를 보낸 때부터 10,199ms면 보류, 10,200ms면 끝냄이다")
	@Test
	void rotate_previousToken_boundaryFromSentAt() {
		// given
		String sid = rotatedLogin();

		// when
		LoginRotation justBefore = loginStore.rotate(sid, "a", "c", SENT_AT.plusMillis(10_199), futureExp(0));
		LoginRotation atBoundary = loginStore.rotate(sid, "a", "d", SENT_AT.plusMillis(10_200), futureExp(0));

		// then
		assertThat(justBefore.outcome()).isEqualTo(Outcome.HELD);
		assertThat(atBoundary.outcome()).isEqualTo(Outcome.ENDED);
		assertThat(redisTemplate.hasKey(key(sid))).isFalse();
	}

	@DisplayName("바로 직전보다 앞의 토큰은 a→b→c 직후라도 끝냄이고 지난 시간은 빈 값이며 키가 없다")
	@Test
	void rotate_olderThanPreviousToken_endsWithoutElapsed() {
		// given
		String sid = newSid();
		loginStore.create(sid, "a", futureExp(0));
		given(clock.instant()).willReturn(SENT_AT);
		loginStore.rotate(sid, "a", "b", SENT_AT, futureExp(0));
		loginStore.rotate(sid, "b", "c", SENT_AT, futureExp(0));

		// when
		LoginRotation result = loginStore.rotate(sid, "a", "d", SENT_AT, futureExp(0));

		// then
		assertThat(result).isEqualTo(LoginRotation.ended(null));
		assertThat(redisTemplate.hasKey(key(sid))).isFalse();
	}

	@DisplayName("한 로그인을 끝내도 다른 로그인은 그대로다")
	@Test
	void rotate_whenEndsOneLogin_leavesOtherLoginIntact() {
		// given
		String ended = rotatedLogin();
		String other = newSid();
		Instant otherExp = futureExp(0);
		loginStore.create(other, "x", otherExp);

		// when
		LoginRotation result = loginStore.rotate(ended, "a", "c", ACCEPTED_AT.plusMillis(10_000), futureExp(0));

		// then
		assertThat(result.outcome()).isEqualTo(Outcome.ENDED);
		assertThat(hash(other)).containsExactly(Map.entry("jti", "x"));
		assertThat(expireTimeMillis(other)).isEqualTo(otherExp.toEpochMilli());
		assertThat(loginStore.rotate(other, "x", "y", SENT_AT, futureExp(60)).outcome()).isEqualTo(Outcome.ROTATED);
	}

	@DisplayName("TTL이 끝나 키가 없어진 로그인의 rotate는 보류이고 다른 로그인은 교체된다")
	@Test
	void rotate_whenOneLoginExpired_holdsItAndRotatesOther() {
		// given
		String expired = newSid();
		String other = newSid();
		// Redis는 자기 시계로 만료를 재므로, 이미 지난 시각을 주어 기다리지 않고 TTL이 끝난 상태를 만든다
		loginStore.create(expired, "a", Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.SECONDS));
		loginStore.create(other, "x", futureExp(0));
		given(clock.instant()).willReturn(SENT_AT);

		// when
		LoginRotation expiredResult = loginStore.rotate(expired, "a", "b", SENT_AT, futureExp(0));
		LoginRotation otherResult = loginStore.rotate(other, "x", "y", SENT_AT, futureExp(0));

		// then
		assertThat(redisTemplate.hasKey(key(expired))).isFalse();
		assertThat(expiredResult.outcome()).isEqualTo(Outcome.HELD);
		assertThat(otherResult.outcome()).isEqualTo(Outcome.ROTATED);
	}

	@DisplayName("end는 토큰 번호를 보지 않고 키를 지우고, 이미 없어도 실패하지 않는다")
	@Test
	void end_deletesKeyAndIsIdempotent() {
		// given
		String sid = newSid();
		loginStore.create(sid, "a", futureExp(0));

		// when
		loginStore.end(sid);
		loginStore.end(sid);

		// then
		assertThat(redisTemplate.hasKey(key(sid))).isFalse();
	}

	/** a를 b로 바꾼 로그인. 교체를 보낸 때는 {@link #SENT_AT}이다 */
	private String rotatedLogin() {
		String sid = newSid();
		loginStore.create(sid, "a", futureExp(0));
		given(clock.instant()).willReturn(SENT_AT);
		loginStore.rotate(sid, "a", "b", SENT_AT, futureExp(0));
		return sid;
	}

	private String newSid() {
		return UUID.randomUUID().toString();
	}

	/** refresh token의 exp처럼 초 아래를 버린 실제 시각. Redis가 자기 시계로 만료를 재므로 실제 시각 기준이어야 한다 */
	private Instant futureExp(long extraSeconds) {
		return Instant.now().plus(Duration.ofDays(7)).plusSeconds(extraSeconds).truncatedTo(ChronoUnit.SECONDS);
	}

	private Map<Object, Object> hash(String sid) {
		return redisTemplate.opsForHash().entries(key(sid));
	}

	private long expireTimeMillis(String sid) {
		return redisTemplate.execute(
			RedisScript.of("return redis.call('PEXPIRETIME', KEYS[1])", Long.class),
			List.of(key(sid))
		);
	}

	private String key(String sid) {
		return "auth:login:" + sid;
	}
}
