package com.commerce.outbox.stock.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.then;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.SimpleTypeConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOffExecution;

import com.commerce.common.log.kafka.TraceIdRecordInterceptor;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;

@ExtendWith(MockitoExtension.class)
class StockRestoreKafkaConsumerConfigTest {

	private static final long ONE_MINUTE_MILLIS = 60_000L;
	private static final long FIVE_MINUTES_MILLIS = 300_000L;

	@Mock
	private ConcurrentKafkaListenerContainerFactoryConfigurer configurer;

	@Mock
	private ConsumerFactory<Object, Object> consumerFactory;

	@Mock
	private KafkaOperations<Object, Object> kafkaOperations;

	@Mock
	private DeadLetterPublishingRecoverer deadLetterRecoverer;

	@Mock
	private StockRestoreAlertPort alertPort;

	@DisplayName("재고 복구 Kafka 리스너 팩토리는 에러 핸들러와 RECORD AckMode를 설정한다")
	@Test
	void stockRestoreKafkaListenerContainerFactory_whenCreateFactory_setErrorHandlerAndAckMode() {
		// given
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(new StandardEnvironment());
		DefaultErrorHandler errorHandler = config.stockRestoreKafkaErrorHandler(alertRecoverer(config));

		// when
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
			config.stockRestoreKafkaListenerContainerFactory(configurer, consumerFactory, errorHandler, new TraceIdRecordInterceptor());

		// then
		then(configurer).should().configure(factory, consumerFactory);
		assertThat(factory.getContainerProperties().getAckMode()).isEqualTo(ContainerProperties.AckMode.RECORD);
	}

	@DisplayName("재고 복구 Kafka 에러 핸들러는 예외 종류가 바뀌어도 다시 시도 횟수를 이어 센다")
	@Test
	void stockRestoreKafkaErrorHandler_whenCreate_keepsAttemptsOnExceptionChange() {
		// given
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(new StandardEnvironment());

		// when
		DefaultErrorHandler errorHandler = config.stockRestoreKafkaErrorHandler(alertRecoverer(config));

		// then
		Object failureTracker = ReflectionTestUtils.invokeMethod(errorHandler, "getFailureTracker");
		assertThat(ReflectionTestUtils.getField(failureTracker, "resetStateOnExceptionChange")).isEqualTo(false);
	}

	@DisplayName("설정이 없을 때의 다시 시도 기본값은 1초부터 두 배씩 30초까지 기다려 합이 121초다")
	@Test
	void stockRestoreConsumerBackOff_whenNoProperties_waitsWithinLimits() {
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(new StandardEnvironment());

		List<Long> intervals = intervalsOf(config.stockRestoreConsumerBackOff());

		assertThat(intervals).containsExactly(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L);
		assertWithinWaitLimits(intervals);
	}

	@DisplayName("운영과 로컬 프로필의 다시 시도 설정은 기다림 한 번이 1분을 넘지 않고 합이 1분 넘게 5분 안이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"application-prod.yml", "application-local.yml"})
	void stockRestoreConsumerBackOff_whenProfileProperties_waitsWithinLimits(String yml) throws IOException {
		StandardEnvironment environment = new StandardEnvironment();
		for (PropertySource<?> source : new YamlPropertySourceLoader().load(yml, new ClassPathResource(yml))) {
			environment.getPropertySources().addFirst(source);
		}
		assertThat(environment.containsProperty("outbox.stock-restore.consumer.retry.max-attempts")).isTrue();
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(environment);

		assertWithinWaitLimits(intervalsOf(config.stockRestoreConsumerBackOff()));
	}

	@DisplayName("DLT를 끈 설정이면 다시 시도를 다 쓴 메시지를 DLT로 보내지 않고 DLT에 남지 않았다고 알린다")
	@Test
	void stockRestoreUnconfirmedAlertRecoverer_whenDltDisabled_alertsNotDeadLettered() {
		// given
		StandardEnvironment environment = new StandardEnvironment();
		environment.getSystemProperties().put("outbox.stock-restore.consumer.dlt.enabled", "false");
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(environment);
		StockRestoreUnconfirmedAlertRecoverer recoverer = alertRecoverer(config);
		ConsumerRecord<Object, Object> record = new ConsumerRecord<>("stock-restore-events", 0, 7L, null, "{\"broken\"");

		try {
			// when
			recoverer.accept(record, null, new IllegalStateException("restore failed"));
		} finally {
			environment.getSystemProperties().remove("outbox.stock-restore.consumer.dlt.enabled");
		}

		// then
		then(deadLetterRecoverer).shouldHaveNoInteractions();
		then(alertPort).should().notifyStockRestoreUnconfirmed(isNull(), isNull(),
			eq("stock-restore-events-0@7"), eq("IllegalStateException"), eq(false));
	}

	@DisplayName("DLT를 켠 설정이면 다시 시도를 다 쓴 메시지를 DLT로 보내고 DLT에 남았다고 알린다")
	@Test
	void stockRestoreUnconfirmedAlertRecoverer_whenDltEnabled_publishesToDltAndAlerts() {
		// given
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(new StandardEnvironment());
		StockRestoreUnconfirmedAlertRecoverer recoverer = alertRecoverer(config);
		ConsumerRecord<Object, Object> record = new ConsumerRecord<>("stock-restore-events", 0, 7L, null, "{\"broken\"");
		IllegalStateException failure = new IllegalStateException("restore failed");

		// when
		recoverer.accept(record, null, failure);

		// then
		then(deadLetterRecoverer).should().accept(record, null, failure);
		then(alertPort).should().notifyStockRestoreUnconfirmed(isNull(), isNull(),
			eq("stock-restore-events-0@7"), eq("IllegalStateException"), eq(true));
	}

	@DisplayName("재고 복구 Kafka DLT recoverer를 생성한다")
	@Test
	void stockRestoreDeadLetterPublishingRecoverer_whenCreate_returnRecoverer() {
		StockRestoreKafkaConsumerConfig config = configResolvedFrom(new StandardEnvironment());

		assertThat(config.stockRestoreDeadLetterPublishingRecoverer(kafkaOperations)).isNotNull();
	}

	private StockRestoreUnconfirmedAlertRecoverer alertRecoverer(StockRestoreKafkaConsumerConfig config) {
		return config.stockRestoreUnconfirmedAlertRecoverer(deadLetterRecoverer, alertPort,
			Jackson2ObjectMapperBuilder.json().build());
	}

	/** 필드의 {@code @Value} 식을 주어진 환경으로 풀어 넣는다. 환경에 값이 없으면 식의 기본값이 들어간다. */
	private static StockRestoreKafkaConsumerConfig configResolvedFrom(StandardEnvironment environment) {
		StockRestoreKafkaConsumerConfig config = new StockRestoreKafkaConsumerConfig();
		SimpleTypeConverter converter = new SimpleTypeConverter();
		for (Field field : StockRestoreKafkaConsumerConfig.class.getDeclaredFields()) {
			Value value = field.getAnnotation(Value.class);
			if (value == null) {
				continue;
			}
			String resolved = environment.resolveRequiredPlaceholders(value.value());
			ReflectionTestUtils.setField(config, field.getName(), converter.convertIfNecessary(resolved, field.getType()));
		}
		return config;
	}

	private static List<Long> intervalsOf(ExponentialBackOffWithMaxRetries backOff) {
		BackOffExecution execution = backOff.start();
		List<Long> intervals = new ArrayList<>();
		for (long next = execution.nextBackOff(); next != BackOffExecution.STOP; next = execution.nextBackOff()) {
			intervals.add(next);
		}
		return intervals;
	}

	private static void assertWithinWaitLimits(List<Long> intervals) {
		assertThat(intervals).isNotEmpty().allSatisfy(interval -> assertThat(interval).isLessThanOrEqualTo(ONE_MINUTE_MILLIS));
		long total = intervals.stream().mapToLong(Long::longValue).sum();
		assertThat(total).isGreaterThan(ONE_MINUTE_MILLIS).isLessThanOrEqualTo(FIVE_MINUTES_MILLIS);
	}
}
