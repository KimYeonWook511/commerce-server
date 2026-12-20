package com.commerce.outbox.stock.infrastructure.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import com.commerce.common.kafka.exception.KafkaConsumeNonRetryableException;
import com.commerce.common.log.kafka.TraceIdRecordInterceptor;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
public class StockRestoreKafkaConsumerConfig {

	@Value("${outbox.stock-restore.consumer.retry.initial-interval-millis:1000}")
	private long initialIntervalMillis;

	@Value("${outbox.stock-restore.consumer.retry.multiplier:2.0}")
	private double multiplier;

	@Value("${outbox.stock-restore.consumer.retry.max-interval-millis:30000}")
	private long maxIntervalMillis;

	@Value("${outbox.stock-restore.consumer.retry.max-attempts:9}")
	private int maxAttempts;

	@Value("${outbox.stock-restore.consumer.dlt.enabled:true}")
	private boolean dltEnabled;

	@Value("${outbox.stock-restore.consumer.dlt.suffix:.DLT}")
	private String dltSuffix;

	@Bean
	public DeadLetterPublishingRecoverer stockRestoreDeadLetterPublishingRecoverer(
		KafkaOperations<Object, Object> kafkaOperations
	) {
		return new DeadLetterPublishingRecoverer(
			kafkaOperations,
			(ConsumerRecord<?, ?> record, Exception ex) ->
				new TopicPartition(record.topic() + dltSuffix, record.partition())
		);
	}

	@Bean
	public StockRestoreUnconfirmedAlertRecoverer stockRestoreUnconfirmedAlertRecoverer(
		DeadLetterPublishingRecoverer stockRestoreDeadLetterPublishingRecoverer,
		StockRestoreAlertPort stockRestoreAlertPort,
		ObjectMapper objectMapper
	) {
		return new StockRestoreUnconfirmedAlertRecoverer(
			dltEnabled ? stockRestoreDeadLetterPublishingRecoverer : null, stockRestoreAlertPort, objectMapper);
	}

	@Bean
	public DefaultErrorHandler stockRestoreKafkaErrorHandler(
		StockRestoreUnconfirmedAlertRecoverer stockRestoreUnconfirmedAlertRecoverer
	) {
		// 형식이 깨진 메시지는 바로 recoverer로 보내고, 그 밖의 예외는 백오프 정책으로 다시 시도한다.
		DefaultErrorHandler errorHandler =
			new DefaultErrorHandler(stockRestoreUnconfirmedAlertRecoverer, stockRestoreConsumerBackOff());
		errorHandler.addNotRetryableExceptions(KafkaConsumeNonRetryableException.class);
		// 장애 중 예외 종류가 번갈아 나도 기다림이 처음부터 다시 시작하지 않게 횟수를 이어 센다.
		errorHandler.setResetStateOnExceptionChange(false);
		return errorHandler;
	}

	@Bean
	public ConcurrentKafkaListenerContainerFactory<Object, Object> stockRestoreKafkaListenerContainerFactory(
		ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
		ConsumerFactory<Object, Object> consumerFactory,
		DefaultErrorHandler stockRestoreKafkaErrorHandler,
		TraceIdRecordInterceptor traceIdRecordInterceptor
	) {
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
			new ConcurrentKafkaListenerContainerFactory<>();
		configurer.configure(factory, consumerFactory);
		factory.setRecordInterceptor(traceIdRecordInterceptor);
		factory.setCommonErrorHandler(stockRestoreKafkaErrorHandler);
		// 개별 메시지 단위로 ack 처리하여 실패 영향 범위를 줄인다.
		factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
		return factory;
	}

	ExponentialBackOffWithMaxRetries stockRestoreConsumerBackOff() {
		// maxAttempts는 최초 1회 시도를 포함하므로 backoff에는 재시도 횟수(maxAttempts - 1)를 전달함
		int maxRetries = Math.max(maxAttempts - 1, 0);
		ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(maxRetries);
		backOff.setInitialInterval(initialIntervalMillis);
		backOff.setMultiplier(multiplier);
		backOff.setMaxInterval(maxIntervalMillis);
		return backOff;
	}
}
