package com.commerce.auth.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.auth.application.port.vo.LoginRotation;
import com.commerce.auth.domain.exception.AuthErrorCode;
import com.commerce.auth.domain.exception.AuthException;
import com.commerce.common.alert.ManualOpsAlertExecutor;
import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.alert.slack.FakeSlackChannels;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.lettuce.core.RedisCommandTimeoutException;

/** 로그인 저장소를 실제 알림 부품과 함께 불러, 무엇을 저장소의 성공과 실패로 세는지 본다 */
@DisplayName("로그인 저장소 실패 알림")
@ExtendWith(MockitoExtension.class)
class RedisLoginStoreFailureAlertTest {

	private static final Instant ARRIVED_AT = Instant.parse("2026-12-23T01:00:00Z");
	private static final Instant EXP = Instant.parse("2026-12-30T01:00:00Z");

	@Mock
	private StringRedisTemplate redisTemplate;

	private final ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(at("10:00:00"));
	private FakeSlackChannels channels;
	private SustainedFailureAlert alert;
	private RedisLoginStore store;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		alert = new SustainedFailureAlert(executor.clock(), executor, channels.sender());
		store = new RedisLoginStore(redisTemplate, executor.clock(), alert, Duration.ofMillis(200));
	}

	@AfterEach
	void tearDown() {
		channels.close();
	}

	@DisplayName("세 동작의 실패를 함께 세어 3분이 지난 실패에서 자기 주소로 알리고, 던지는 예외는 그대로다")
	@Test
	void call_whenFailingForThreeMinutes_alerts() {
		redisDown();
		assertUnavailableAt("10:00:00", Operation.CREATE);
		assertUnavailableAt("10:01:00", Operation.END);
		assertUnavailableAt("10:02:59", Operation.ROTATE);
		channels.assertNothingSent();

		assertUnavailableAt("10:03:00", Operation.CREATE);

		assertThat(channels.onlyTextSentTo(OpsAlertKind.LOGIN_STORE_FAILURE)).isEqualTo("""
			로그인 저장소에 닿지 못한다
			2026-12-23 10:00:00부터, 마지막 예외 QueryTimeoutException(RedisCommandTimeoutException)""");
	}

	@DisplayName("어느 동작이든 저장소가 답하면 이어지는 실패가 끝난다. 재발급을 거절한 답도 같다")
	@ParameterizedTest
	@EnumSource(Operation.class)
	void call_whenStoreAnswers_endsFailure(Operation answered) {
		redisDown();
		assertUnavailableAt("10:00:00", Operation.CREATE);
		redisUp("HELD");
		executor.advanceTo(at("10:01:00"));
		answered.call.accept(store);
		redisDown();

		assertUnavailableAt("10:04:00", Operation.CREATE);

		channels.assertNothingSent();
	}

	@DisplayName("세다가 예외가 나도 로그인 저장소의 결과는 그대로이고 난 예외는 WARN 로그로 남는다")
	@Test
	void call_whenCountingFails_keepsResult() {
		ReflectionTestUtils.setField(alert, "ongoingFailures", mock(Map.class, invocation -> {
			throw new IllegalStateException("집계 고장");
		}));
		Logger logger = (Logger)LoggerFactory.getLogger(SustainedFailureAlert.class);
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		logs.start();
		logger.addAppender(logs);
		try {
			redisUp("ROTATED");
			assertThat(store.rotate("sid-1", "jti-a", "jti-b", ARRIVED_AT, EXP)).isEqualTo(LoginRotation.rotated());
			redisDown();
			assertUnavailableAt("10:00:10", Operation.CREATE);
		} finally {
			logger.detachAppender(logs);
		}

		assertThat(logs.list).hasSize(2).allSatisfy(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getThrowableProxy().getMessage()).isEqualTo("집계 고장");
		});
	}

	private void assertUnavailableAt(String time, Operation operation) {
		executor.advanceTo(at(time));
		ThrowingCallable call = () -> operation.call.accept(store);
		assertThatThrownBy(call)
			.isInstanceOfSatisfying(AuthException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_UNAVAILABLE))
			.hasCauseInstanceOf(QueryTimeoutException.class);
		executor.runPending();
	}

	private void redisDown() {
		answerWith(() -> {
			throw new QueryTimeoutException("timeout", new RedisCommandTimeoutException());
		});
	}

	private void redisUp(String rotation) {
		answerWith(() -> List.of(rotation));
	}

	/** 만들기는 답을 읽지 않아 재발급의 답을 함께 쓴다 */
	private void answerWith(Supplier<List<String>> reply) {
		lenient().doAnswer(invocation -> reply.get())
			.when(redisTemplate).execute(any(RedisScript.class), anyList(), any(Object[].class));
		lenient().doAnswer(invocation -> !reply.get().isEmpty()).when(redisTemplate).delete(anyString());
	}

	private static LocalDateTime at(String time) {
		return LocalDateTime.parse("2026-12-23T" + time);
	}

	private enum Operation {
		CREATE(store -> store.create("sid-1", "jti-a", EXP)),
		ROTATE(store -> store.rotate("sid-1", "jti-a", "jti-b", ARRIVED_AT, EXP)),
		END(store -> store.end("sid-1"));

		private final Consumer<RedisLoginStore> call;

		Operation(Consumer<RedisLoginStore> call) {
			this.call = call;
		}
	}
}
