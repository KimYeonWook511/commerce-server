package com.commerce.auth.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.alert.SustainedFailureAlert;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** Redis가 명령을 실행하지 못한 실패를 로그인 저장소 장애로 바꾸는지 본다 */
@ExtendWith(MockitoExtension.class)
class RedisLoginStoreTest {

	private static final Instant EXP = Instant.parse("2026-12-11T00:00:00Z");
	private static final Instant ARRIVED_AT = Instant.parse("2026-12-04T00:00:00Z");

	@Mock
	private StringRedisTemplate redisTemplate;

	@Mock
	private SustainedFailureAlert sustainedFailureAlert;

	private RedisLoginStore store;
	private ListAppender<ILoggingEvent> listAppender;
	private Logger logger;

	@BeforeEach
	void setUp() {
		Clock clock = Clock.fixed(ARRIVED_AT, ZoneOffset.UTC);
		store = new RedisLoginStore(redisTemplate, clock, sustainedFailureAlert, Duration.ofMillis(200));

		logger = (Logger)LoggerFactory.getLogger(RedisLoginStore.class);
		listAppender = new ListAppender<>();
		listAppender.start();
		logger.addAppender(listAppender);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(listAppender);
	}

	@DisplayName("create가 응답 시간 초과로 실패하면 LOGIN_UNAVAILABLE로 바꾸고 원인을 싣는다")
	@Test
	void create_whenCommandTimesOut_throwsLoginUnavailable() {
		// given
		given(redisTemplate.execute(any(RedisScript.class), anyList(), any(Object[].class)))
			.willThrow(new QueryTimeoutException("timeout"));

		// when & then
		assertThatThrownBy(() -> store.create("sid-1", "jti-a", EXP))
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_UNAVAILABLE))
			.hasCauseInstanceOf(QueryTimeoutException.class);
	}

	@DisplayName("rotate가 연결 실패로 끝나면 LOGIN_UNAVAILABLE로 바꾸고 원인을 싣는다")
	@Test
	void rotate_whenConnectionFails_throwsLoginUnavailable() {
		// given
		given(redisTemplate.execute(any(RedisScript.class), anyList(), any(Object[].class)))
			.willThrow(new RedisConnectionFailureException("connection refused"));

		// when & then
		assertThatThrownBy(() -> store.rotate("sid-1", "jti-a", "jti-b", ARRIVED_AT, EXP))
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_UNAVAILABLE))
			.hasCauseInstanceOf(RedisConnectionFailureException.class);
	}

	@DisplayName("end가 응답 시간 초과로 실패하면 LOGIN_UNAVAILABLE로 바꾸고 원인을 싣는다")
	@Test
	void end_whenCommandTimesOut_throwsLoginUnavailable() {
		// given
		given(redisTemplate.delete("auth:login:sid-1")).willThrow(new QueryTimeoutException("timeout"));

		// when & then
		assertThatThrownBy(() -> store.end("sid-1"))
			.isInstanceOf(AuthException.class)
			.satisfies(e -> assertThat(((AuthException)e).getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_UNAVAILABLE))
			.hasCauseInstanceOf(QueryTimeoutException.class);
	}

	@DisplayName("저장소 실패는 stack trace 없이 예외 메시지만 담은 WARN 하나로 남긴다")
	@Test
	void rotate_whenFails_logsSingleWarnWithoutStackTrace() {
		// given
		given(redisTemplate.execute(any(RedisScript.class), anyList(), any(Object[].class)))
			.willThrow(new QueryTimeoutException("timeout"));

		// when
		assertThatThrownBy(() -> store.rotate("sid-1", "jti-a", "jti-b", ARRIVED_AT, EXP))
			.isInstanceOf(AuthException.class);

		// then
		assertThat(listAppender.list).hasSize(1);
		ILoggingEvent event = listAppender.list.get(0);
		assertThat(event.getLevel()).isEqualTo(Level.WARN);
		assertThat(event.getThrowableProxy()).isNull();
		assertThat(event.getFormattedMessage()).contains("timeout").doesNotContain("jti-a", "jti-b");
	}
}
