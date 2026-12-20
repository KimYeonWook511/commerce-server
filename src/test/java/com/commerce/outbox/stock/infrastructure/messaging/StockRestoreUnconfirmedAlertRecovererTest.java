package com.commerce.outbox.stock.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

import com.commerce.outbox.domain.OutboxAggregateType;
import com.commerce.outbox.domain.OutboxEventType;
import com.commerce.outbox.infrastructure.messaging.OutboxRelayMessage;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

@ExtendWith(MockitoExtension.class)
@DisplayName("재고 복구 확인 안 됨 알림 recoverer")
class StockRestoreUnconfirmedAlertRecovererTest {

	private static final String TOPIC = "stock-restore-events";
	private static final String LOCATION = TOPIC + "-0@7";
	private static final String EVENT_ID = "01ARZ3NDEKTSV4RRFFQ69G5FAV";
	private static final String SECRET_DETAIL = "insert into stock values (1, 2)";

	private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();

	@Mock
	private ConsumerAwareRecordRecoverer deadLetterRecoverer;

	@Mock
	private StockRestoreAlertPort alertPort;

	private Logger recovererLogger;
	private RecordingAppender logs;

	@BeforeEach
	void setUp() {
		recovererLogger = (Logger)LoggerFactory.getLogger(StockRestoreUnconfirmedAlertRecoverer.class);
		logs = new RecordingAppender();
		logs.start();
		recovererLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		recovererLogger.detachAppender(logs);
	}

	@DisplayName("원인 예외를 ERROR로 남긴 뒤 DLT로 보내고, 주문·이벤트 식별자와 위치, 감싼 예외의 원인 이름을 알린다")
	@Test
	void accept_whenRetriesExhausted_logsThenDeadLettersThenAlerts() throws Exception {
		// given
		ConsumerRecord<Object, Object> record = recordOf(relayMessageJson());
		IllegalStateException cause = new IllegalStateException(SECRET_DETAIL);
		ListenerExecutionFailedException failure = new ListenerExecutionFailedException("listener failed", cause);
		List<Integer> errorLogCountAtDeadLetter = new ArrayList<>();
		willAnswer(invocation -> {
			errorLogCountAtDeadLetter.add(logs.count(Level.ERROR));
			return null;
		}).given(deadLetterRecoverer).accept(record, null, failure);

		// when
		recoverer(deadLetterRecoverer).accept(record, null, failure);

		// then
		InOrder order = inOrder(deadLetterRecoverer, alertPort);
		order.verify(deadLetterRecoverer).accept(record, null, failure);
		order.verify(alertPort).notifyStockRestoreUnconfirmed(1L, EVENT_ID, LOCATION, "IllegalStateException", true);
		assertThat(errorLogCountAtDeadLetter).containsExactly(1);
		ILoggingEvent errorLog = logs.only(Level.ERROR);
		assertThat(errorLog.getFormattedMessage()).contains("orderId=1", EVENT_ID, LOCATION);
		assertThat(errorLog.getThrowableProxy()).isNotNull();
	}

	@DisplayName("알림의 사유에는 예외 메시지를 싣지 않고 예외의 단순 클래스 이름만 싣는다")
	@Test
	void accept_whenAlerting_doesNotCarryExceptionMessage() throws Exception {
		recoverer(deadLetterRecoverer).accept(recordOf(relayMessageJson()), null, new IllegalStateException(SECRET_DETAIL));

		then(alertPort).should().notifyStockRestoreUnconfirmed(1L, EVENT_ID, LOCATION, "IllegalStateException", true);
	}

	@DisplayName("형식이 깨진 메시지면 주문·이벤트 식별자 없이 토픽·파티션·오프셋을 알린다")
	@Test
	void accept_whenMessageMalformed_alertsLocationOnly() {
		recoverer(deadLetterRecoverer).accept(recordOf("{\"invalid-json\""), null, new IllegalStateException("broken"));

		then(alertPort).should().notifyStockRestoreUnconfirmed(isNull(), isNull(), eq(LOCATION),
			eq("IllegalStateException"), eq(true));
	}

	@DisplayName("DLT로 보내기가 실패하면 원인 예외를 함께 담아 던지고 알리지 않는다")
	@Test
	void accept_whenDeadLetterFails_throwsWithCauseSuppressedAndDoesNotAlert() throws Exception {
		// given
		ConsumerRecord<Object, Object> record = recordOf(relayMessageJson());
		IllegalStateException failure = new IllegalStateException("restore failed");
		KafkaException deadLetterFailure = new KafkaException("dlt send failed");
		willThrow(deadLetterFailure).given(deadLetterRecoverer).accept(record, null, failure);

		// when
		Throwable thrown = catchThrowable(() -> recoverer(deadLetterRecoverer).accept(record, null, failure));

		// then
		assertThat(thrown).isSameAs(deadLetterFailure);
		assertThat(thrown.getSuppressed()).containsExactly(failure);
		then(alertPort).should(never()).notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean());
	}

	@DisplayName("알림이 실패해도 던지지 않고 주문 식별자·위치와 알림 실패 예외를 ERROR로 남긴다")
	@Test
	void accept_whenAlertFails_logsErrorAndReturnsNormally() throws Exception {
		// given
		ConsumerRecord<Object, Object> record = recordOf(relayMessageJson());
		RuntimeException alertFailure = new RuntimeException("slack down");
		willThrow(alertFailure).given(alertPort)
			.notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean());

		// when
		assertThatCode(() -> recoverer(deadLetterRecoverer).accept(record, null, new IllegalStateException("x")))
			.doesNotThrowAnyException();

		// then
		then(deadLetterRecoverer).should().accept(eq(record), isNull(), any());
		assertThat(logs.events(Level.ERROR)).hasSize(2);
		ILoggingEvent alertFailureLog = logs.events(Level.ERROR).get(1);
		assertThat(alertFailureLog.getFormattedMessage()).contains("orderId=1", LOCATION);
		assertThat(alertFailureLog.getThrowableProxy().getMessage()).isEqualTo("slack down");
	}

	@DisplayName("DLT를 끈 설정이면 DLT로 보내지 않고 DLT에 남지 않았다고 알린다")
	@Test
	void accept_whenDltDisabled_alertsNotDeadLettered() throws Exception {
		recoverer(null).accept(recordOf(relayMessageJson()), null, new IllegalStateException("x"));

		then(alertPort).should().notifyStockRestoreUnconfirmed(1L, EVENT_ID, LOCATION, "IllegalStateException", false);
		assertThat(logs.only(Level.ERROR).getThrowableProxy()).isNotNull();
	}

	private StockRestoreUnconfirmedAlertRecoverer recoverer(ConsumerAwareRecordRecoverer deadLetter) {
		return new StockRestoreUnconfirmedAlertRecoverer(deadLetter, alertPort, objectMapper);
	}

	private static ConsumerRecord<Object, Object> recordOf(String value) {
		return new ConsumerRecord<>(TOPIC, 0, 7L, null, value);
	}

	private String relayMessageJson() throws Exception {
		return objectMapper.writeValueAsString(OutboxRelayMessage.builder()
			.eventId(EVENT_ID)
			.eventType(OutboxEventType.STOCK_RESTORE_REQUESTED)
			.aggregateType(OutboxAggregateType.ORDER)
			.aggregateId(1L)
			.payload("{\"orderId\":1}")
			.occurredAt(LocalDateTime.of(2026, 12, 20, 10, 0))
			.build());
	}

	private static final class RecordingAppender extends AppenderBase<ILoggingEvent> {

		private final List<ILoggingEvent> events = new ArrayList<>();

		@Override
		protected synchronized void append(ILoggingEvent event) {
			events.add(event);
		}

		synchronized List<ILoggingEvent> events(Level level) {
			return events.stream().filter(event -> event.getLevel() == level).toList();
		}

		int count(Level level) {
			return events(level).size();
		}

		ILoggingEvent only(Level level) {
			List<ILoggingEvent> matched = events(level);
			assertThat(matched).hasSize(1);
			return matched.get(0);
		}
	}
}
