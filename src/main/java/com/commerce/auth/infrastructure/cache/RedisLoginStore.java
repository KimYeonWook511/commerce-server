package com.commerce.auth.infrastructure.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import com.commerce.auth.application.port.LoginStore;
import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;

import lombok.extern.slf4j.Slf4j;

/**
 * 로그인 하나를 Hash 키 하나({@code jti}·{@code preJti}·{@code rotatedAt})로 두고, 읽기와 판정·변경을 Lua 한 번에 한다.
 * 앱에서 읽고 판정한 뒤 쓰면 그 사이 다른 재발급·로그아웃이 끼어들어 결과가 하나로 정해지지 않는다.
 */
@Slf4j
@Component
public class RedisLoginStore implements LoginStore {

	private static final String KEY_PREFIX = "auth:login:";
	private static final String ALERT_NAME = "로그인 저장소";

	/** 바로 직전 refresh token이 이 시간 안에 닿으면 탭들의 겹친 재발급으로 보고 로그인을 끝내지 않는다 */
	private static final Duration PREVIOUS_TOKEN_GRACE = Duration.ofSeconds(10);

	private static final RedisScript<Long> CREATE_SCRIPT = RedisScript.of("""
		redis.call('HSET', KEYS[1], 'jti', ARGV[1])
		redis.call('PEXPIREAT', KEYS[1], ARGV[2])
		return 1
		""", Long.class);

	/**
	 * ARGV: 쿠키의 jti, 새 jti, 닿은 때, 받아들인 때, exp(밀리초), 유예(밀리초).
	 * 새 jti가 이미 최신이면 Redis 클라이언트가 답을 못 받고 다시 보낸 같은 요청이라 교체로 답한다.
	 */
	@SuppressWarnings("rawtypes")
	private static final RedisScript<List> ROTATE_SCRIPT = RedisScript.of("""
		local fields = redis.call('HMGET', KEYS[1], 'jti', 'preJti', 'rotatedAt')
		local jti, preJti, rotatedAt = fields[1], fields[2], fields[3]
		if not jti then
			return {'HELD'}
		end
		if jti == ARGV[2] then
			return {'ROTATED'}
		end
		if jti == ARGV[1] then
			redis.call('HSET', KEYS[1], 'jti', ARGV[2], 'preJti', ARGV[1], 'rotatedAt', ARGV[4])
			redis.call('PEXPIREAT', KEYS[1], ARGV[5])
			return {'ROTATED'}
		end
		if preJti == ARGV[1] then
			local elapsed = tonumber(ARGV[3]) - tonumber(rotatedAt)
			if elapsed < tonumber(ARGV[6]) then
				return {'HELD'}
			end
			redis.call('DEL', KEYS[1])
			return {'ENDED', elapsed}
		end
		redis.call('DEL', KEYS[1])
		return {'ENDED'}
		""", List.class);

	private final StringRedisTemplate redisTemplate;
	private final Clock clock;
	private final SustainedFailureAlert sustainedFailureAlert;
	private final Duration commandTimeout;

	public RedisLoginStore(
		StringRedisTemplate redisTemplate,
		Clock clock,
		SustainedFailureAlert sustainedFailureAlert,
		@Value("${spring.data.redis.timeout}") Duration commandTimeout
	) {
		this.redisTemplate = redisTemplate;
		this.clock = clock;
		this.sustainedFailureAlert = sustainedFailureAlert;
		this.commandTimeout = commandTimeout;
	}

	@Override
	public void create(String sid, String jti, Instant exp) {
		try {
			redisTemplate.execute(CREATE_SCRIPT, List.of(buildKey(sid)), jti, String.valueOf(exp.toEpochMilli()));
		} catch (DataAccessException e) {
			throw unavailable("만들기", sid, e);
		}
		recordAnswered();
	}

	@Override
	public LoginRotation rotate(String sid, String cookieJti, String newJti, Instant arrivedAt, Instant exp) {
		List<?> reply;
		try {
			// Redis가 실제로 실행한 때보다 늦게 잡아, 잰 시각의 10초 판정이 로그인을 끝내는 쪽보다 보류 쪽으로 기울게 한다
			Instant acceptedAt = clock.instant().plus(commandTimeout);
			reply = redisTemplate.execute(
				ROTATE_SCRIPT,
				List.of(buildKey(sid)),
				cookieJti,
				newJti,
				String.valueOf(arrivedAt.toEpochMilli()),
				String.valueOf(acceptedAt.toEpochMilli()),
				String.valueOf(exp.toEpochMilli()),
				String.valueOf(PREVIOUS_TOKEN_GRACE.toMillis())
			);
		} catch (DataAccessException e) {
			throw unavailable("재발급", sid, e);
		}
		recordAnswered();
		return toRotation(reply);
	}

	@Override
	public void end(String sid) {
		try {
			redisTemplate.delete(buildKey(sid));
		} catch (DataAccessException e) {
			throw unavailable("끝내기", sid, e);
		}
		recordAnswered();
	}

	private LoginRotation toRotation(List<?> reply) {
		String outcome = (String)reply.get(0);
		return switch (outcome) {
			case "ROTATED" -> LoginRotation.rotated();
			case "HELD" -> LoginRotation.held();
			case "ENDED" -> LoginRotation.ended(reply.size() > 1 ? (Long)reply.get(1) : null);
			default -> throw new IllegalStateException("알 수 없는 재발급 판정: " + outcome);
		};
	}

	/** 재발급을 거절한 답도 저장소에 닿은 것이라 성공으로 센다 */
	private void recordAnswered() {
		sustainedFailureAlert.recordSuccess(OpsAlertKind.LOGIN_STORE_FAILURE, ALERT_NAME);
	}

	private AuthException unavailable(String operation, String sid, DataAccessException e) {
		log.warn("로그인 {} 실패: sid={}, error={}", operation, sid, e.getMessage());
		sustainedFailureAlert.recordFailure(OpsAlertKind.LOGIN_STORE_FAILURE, ALERT_NAME, e);
		return new AuthException(AuthErrorCode.LOGIN_UNAVAILABLE, e);
	}

	private String buildKey(String sid) {
		return KEY_PREFIX + sid;
	}
}
