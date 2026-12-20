package com.commerce.outbox.stock.infrastructure.messaging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

import com.commerce.outbox.domain.OutboxAggregateType;
import com.commerce.outbox.infrastructure.messaging.OutboxRelayMessage;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * 다시 시도를 다 쓴 재고 복구 메시지를 DLT로 보내고 운영자에게 재고 복구 확인 안 됨을 알린다.
 *
 * <p>DLT로 보내기가 실패하면 던져서 spring-kafka가 그 메시지를 다시 소비하게 하고 알리지 않는다. 알림이 실패하면
 * 던지지 않는다. 던지면 Slack이 멈춘 동안 같은 메시지를 되풀이해 파티션의 다른 복구가 모두 멈춘다.
 */
@Slf4j
public class StockRestoreUnconfirmedAlertRecoverer implements ConsumerAwareRecordRecoverer {

	/** DLT를 끈 설정이면 null */
	private final ConsumerAwareRecordRecoverer deadLetterRecoverer;
	private final StockRestoreAlertPort alertPort;
	private final ObjectMapper objectMapper;

	public StockRestoreUnconfirmedAlertRecoverer(
		ConsumerAwareRecordRecoverer deadLetterRecoverer,
		StockRestoreAlertPort alertPort,
		ObjectMapper objectMapper
	) {
		this.deadLetterRecoverer = deadLetterRecoverer;
		this.alertPort = alertPort;
		this.objectMapper = objectMapper;
	}

	@Override
	public void accept(ConsumerRecord<?, ?> record, Consumer<?, ?> consumer, Exception exception) {
		OutboxRelayMessage message = readRelayMessage(record.value());
		Long orderId = orderIdOf(message);
		String eventId = message == null ? null : message.getEventId();
		String location = record.topic() + "-" + record.partition() + "@" + record.offset();
		String reason = listenerCause(exception).getClass().getSimpleName();

		log.error("재고 복구 확인 안 됨 orderId={} eventId={} location={} dltEnabled={}",
			orderId, eventId, location, deadLetterRecoverer != null, exception);

		if (deadLetterRecoverer != null) {
			try {
				deadLetterRecoverer.accept(record, consumer, exception);
			} catch (RuntimeException deadLetterFailure) {
				if (deadLetterFailure != exception) {
					deadLetterFailure.addSuppressed(exception);
				}
				throw deadLetterFailure;
			}
		}

		try {
			alertPort.notifyStockRestoreUnconfirmed(orderId, eventId, location, reason, deadLetterRecoverer != null);
		} catch (RuntimeException alertFailure) {
			log.error("재고 복구 확인 안 됨 알림 실패 orderId={} location={}", orderId, location, alertFailure);
		}
	}

	private OutboxRelayMessage readRelayMessage(Object value) {
		if (!(value instanceof String json)) {
			return null;
		}
		try {
			return objectMapper.readValue(json, OutboxRelayMessage.class);
		} catch (Exception ignored) {
			// 형식이 깨진 메시지는 식별자 없이 위치만 알린다.
			return null;
		}
	}

	private static Long orderIdOf(OutboxRelayMessage message) {
		if (message == null || message.getAggregateType() != OutboxAggregateType.ORDER) {
			return null;
		}
		return message.getAggregateId();
	}

	private static Throwable listenerCause(Exception exception) {
		if (exception instanceof ListenerExecutionFailedException && exception.getCause() != null) {
			return exception.getCause();
		}
		return exception;
	}
}
