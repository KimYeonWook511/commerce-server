package com.commerce.outbox.stock.presentation.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.matches;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.batch.BatchAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.common.log.kafka.TraceIdKafkaConfig;
import com.commerce.outbox.domain.OutboxAggregateType;
import com.commerce.outbox.domain.OutboxEventType;
import com.commerce.outbox.infrastructure.messaging.OutboxRelayMessage;
import com.commerce.outbox.stock.application.dto.StockRestoreConsumeCommand;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxConsumeService;
import com.commerce.outbox.stock.infrastructure.messaging.StockRestoreKafkaConsumerConfig;
import com.commerce.outbox.stock.application.payload.StockRestoreRequestedPayload;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Tag("docker")
@SpringBootTest(
	classes = StockRestoreKafkaEventConsumerIntegrationTest.TestConfig.class,
	webEnvironment = WebEnvironment.NONE,
	properties = {
		"spring.kafka.listener.auto-startup=true"
	}
)
@TestPropertySource(properties = {
	"spring.kafka.listener.missing-topics-fatal=false",
	"spring.kafka.consumer.auto-offset-reset=earliest",
	"spring.kafka.consumer.properties.max.poll.interval.ms=300000",
	"spring.kafka.consumer.properties.session.timeout.ms=10000"
})
class StockRestoreKafkaEventConsumerIntegrationTest {

	private static final String TOPIC = "stock-restore-events-it-" + UUID.randomUUID();
	private static final String DLT_TOPIC = TOPIC + ".DLT";
	private static final String GROUP_ID = "stock-restore-consumer-it-" + UUID.randomUUID();
	private static final int MAX_ATTEMPTS = 3;
	private static final Long ORDER_ID = 1L;
	private static final String LOCATION_PATTERN = "^" + Pattern.quote(TOPIC) + "-0@\\d+$";

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerKafka(registry);
		registry.add("outbox.stock-restore.relay.topic", () -> TOPIC);
		registry.add("outbox.stock-restore.consumer.group-id", () -> GROUP_ID);
		registry.add("outbox.stock-restore.consumer.retry.max-attempts", () -> String.valueOf(MAX_ATTEMPTS));
		registry.add("outbox.stock-restore.consumer.retry.initial-interval-millis", () -> "50");
		registry.add("outbox.stock-restore.consumer.retry.multiplier", () -> "1.0");
		registry.add("outbox.stock-restore.consumer.retry.max-interval-millis", () -> "50");
		registry.add("outbox.stock-restore.consumer.dlt.enabled", () -> "true");
		registry.add("outbox.stock-restore.consumer.dlt.suffix", () -> ".DLT");

		TestcontainersSupport.createKafkaTopics(TOPIC, DLT_TOPIC);
	}

	@EnableKafka
	@EnableAutoConfiguration(exclude = {
		DataSourceAutoConfiguration.class,
		HibernateJpaAutoConfiguration.class,
		JpaRepositoriesAutoConfiguration.class,
		RedisAutoConfiguration.class,
		RedisRepositoriesAutoConfiguration.class,
		BatchAutoConfiguration.class
	})
	@Import({
		TraceIdKafkaConfig.class,
		StockRestoreKafkaEventConsumer.class,
		StockRestoreKafkaConsumerConfig.class
	})
	static class TestConfig {
	}

	@Autowired
	private KafkaTemplate<Object, Object> kafkaTemplate;

	@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
	@Autowired
	private KafkaListenerEndpointRegistry kafkaListenerEndpointRegistry;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private StockRestoreOutboxConsumeService stockRestoreOutboxConsumeService;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoSpyBean
	private DeadLetterPublishingRecoverer stockRestoreDeadLetterPublishingRecoverer;

	@BeforeEach
	void setUp() {
		reset(stockRestoreOutboxConsumeService, stockRestoreAlertPort, stockRestoreDeadLetterPublishingRecoverer);
		waitForListenerAssignment();
	}

	@DisplayName("형식이 깨진 메시지는 다시 시도 없이 DLT로 가고, 식별자 없이 토픽·파티션·오프셋을 알린다")
	@Test
	void consume_whenMessageMalformed_publishToDltAndAlertLocation() throws Exception {
		// given
		String invalidRelayMessage = "{\"invalid-json\"" + UUID.randomUUID();

		// when
		sendMessage(invalidRelayMessage);

		// then
		ConsumerRecord<String, String> dltRecord = pollDltRecord(invalidRelayMessage);
		assertThat(dltRecord.topic()).isEqualTo(DLT_TOPIC);
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreAlertPort).should().notifyStockRestoreUnconfirmed(isNull(), isNull(),
				matches(LOCATION_PATTERN), eq("KafkaConsumeNonRetryableException"), eq(true))
		);
		then(stockRestoreOutboxConsumeService).should(never()).consume(any());
		assertThat(countDltRecords(invalidRelayMessage, Duration.ofSeconds(1))).isEqualTo(1);
	}

	@DisplayName("정상 메시지를 소비하면 서비스가 1회 호출되고 DLT로 전송되지 않는다")
	@Test
	void consume_whenValidMessage_callServiceOnceAndDoNotPublishToDlt() throws Exception {
		// given
		String relayMessage = toRelayMessageJson("evt-success-" + UUID.randomUUID());

		// when
		sendMessage(relayMessage);

		// then
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreOutboxConsumeService).should(times(1)).consume(any())
		);
		assertThat(pollDltRecordIfExists(relayMessage, Duration.ofSeconds(1))).isNull();
		then(stockRestoreAlertPort).shouldHaveNoInteractions();
	}

	@DisplayName("일시 장애로 몇 번 실패한 뒤 성공하면 성공할 때까지 다시 불리고 DLT와 알림이 없다")
	@Test
	void consume_whenTransientFailureRecovers_retryUntilSuccessWithoutDltOrAlert() throws Exception {
		// given
		String eventId = "evt-recover-" + UUID.randomUUID();
		String relayMessage = toRelayMessageJson(eventId);
		doThrow(new IllegalStateException("db restarting"))
			.doThrow(new IllegalStateException("db restarting"))
			.doNothing()
			.when(stockRestoreOutboxConsumeService)
			.consume(any());

		// when
		sendMessage(relayMessage);

		// then
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreOutboxConsumeService).should(times(MAX_ATTEMPTS)).consume(withEventId(eventId))
		);
		assertThat(pollDltRecordIfExists(relayMessage, Duration.ofSeconds(1))).isNull();
		then(stockRestoreAlertPort).shouldHaveNoInteractions();
	}

	@DisplayName("다시 시도 내내 실패하면 DLT로 한 번 가고, 주문 식별자·이벤트 식별자·위치·예외 종류를 한 번 알린다")
	@Test
	void consume_whenRetryableExceptionPersists_retryThenPublishToDltAndAlertOnce() throws Exception {
		// given
		String eventId = "evt-retry-" + UUID.randomUUID();
		String relayMessage = toRelayMessageJson(eventId);
		doThrow(new IllegalStateException("restore failed"))
			.when(stockRestoreOutboxConsumeService)
			.consume(any());

		// when
		sendMessage(relayMessage);

		// then
		ConsumerRecord<String, String> dltRecord = pollDltRecord(relayMessage);
		assertThat(dltRecord.topic()).isEqualTo(DLT_TOPIC);
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreAlertPort).should().notifyStockRestoreUnconfirmed(eq(ORDER_ID), eq(eventId),
				matches(LOCATION_PATTERN), eq("IllegalStateException"), eq(true))
		);
		then(stockRestoreOutboxConsumeService).should(times(MAX_ATTEMPTS)).consume(withEventId(eventId));
		assertThat(countDltRecords(relayMessage, Duration.ofSeconds(1))).isEqualTo(1);
		then(stockRestoreAlertPort).should(times(1))
			.notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean());
	}

	@DisplayName("다시 시도 중 예외 종류가 바뀌어도 횟수를 이어 세어 같은 횟수에서 DLT로 간다")
	@Test
	void consume_whenExceptionTypeAlternates_publishToDltAtSameAttempts() throws Exception {
		// given
		String eventId = "evt-alternate-" + UUID.randomUUID();
		String relayMessage = toRelayMessageJson(eventId);
		doThrow(new IllegalStateException("connection refused"))
			.doThrow(new IllegalArgumentException("connection timeout"))
			.doThrow(new IllegalStateException("connection refused"))
			.doThrow(new IllegalArgumentException("connection timeout"))
			.doNothing()
			.when(stockRestoreOutboxConsumeService)
			.consume(any());

		// when
		sendMessage(relayMessage);

		// then
		pollDltRecord(relayMessage);
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreAlertPort).should().notifyStockRestoreUnconfirmed(eq(ORDER_ID), eq(eventId),
				matches(LOCATION_PATTERN), eq("IllegalStateException"), eq(true))
		);
		then(stockRestoreOutboxConsumeService).should(times(MAX_ATTEMPTS)).consume(withEventId(eventId));
	}

	@DisplayName("알림 보내기가 실패해도 그 메시지를 다시 처리하지 않고 같은 파티션의 다음 메시지를 처리한다")
	@Test
	void consume_whenAlertFails_doNotReprocessAndConsumeNextMessage() throws Exception {
		// given
		String failingEventId = "evt-alert-fail-" + UUID.randomUUID();
		String nextEventId = "evt-next-" + UUID.randomUUID();
		String failingMessage = toRelayMessageJson(failingEventId);
		doAnswer(invocation -> {
			StockRestoreConsumeCommand command = invocation.getArgument(0);
			if (failingEventId.equals(command.getEventId())) {
				throw new IllegalStateException("restore failed");
			}
			return null;
		}).when(stockRestoreOutboxConsumeService).consume(any());
		doThrow(new IllegalStateException("slack down"))
			.when(stockRestoreAlertPort)
			.notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean());

		// when
		sendMessage(failingMessage);
		sendMessage(toRelayMessageJson(nextEventId));

		// then
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
			then(stockRestoreOutboxConsumeService).should(times(1)).consume(withEventId(nextEventId))
		);
		assertThat(countDltRecords(failingMessage, Duration.ofSeconds(1))).isEqualTo(1);
		then(stockRestoreOutboxConsumeService).should(times(MAX_ATTEMPTS)).consume(withEventId(failingEventId));
		then(stockRestoreAlertPort).should(times(1))
			.notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean());
	}

	@DisplayName("DLT로 보내기가 실패하면 메시지가 버려지지 않고 다시 소비되며, DLT로 보내지 못한 동안 알림이 없다")
	@Test
	void consume_whenDeadLetterPublishFails_reconsumeWithoutAlertUntilPublished() throws Exception {
		// given
		String eventId = "evt-dlt-fail-" + UUID.randomUUID();
		String relayMessage = toRelayMessageJson(eventId);
		doThrow(new IllegalStateException("restore failed"))
			.when(stockRestoreOutboxConsumeService)
			.consume(any());
		AtomicInteger alertsBeforeDeadLettered = new AtomicInteger(-1);
		doAnswer(invocation -> {
			alertsBeforeDeadLettered.set(mockingDetails(stockRestoreAlertPort).getInvocations().size());
			throw new KafkaException("dlt unavailable");
		}).doCallRealMethod()
			.when(stockRestoreDeadLetterPublishingRecoverer)
			.accept(any(ConsumerRecord.class), any(), any(Exception.class));

		// when
		sendMessage(relayMessage);

		// then
		pollDltRecord(relayMessage);
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			then(stockRestoreAlertPort).should(times(1))
				.notifyStockRestoreUnconfirmed(any(), any(), any(), any(), anyBoolean())
		);
		assertThat(alertsBeforeDeadLettered.get()).isZero();
		then(stockRestoreOutboxConsumeService).should(times(MAX_ATTEMPTS * 2)).consume(withEventId(eventId));
		assertThat(countDltRecords(relayMessage, Duration.ofSeconds(1))).isEqualTo(1);
	}

	private void waitForListenerAssignment() {
		for (MessageListenerContainer container : kafkaListenerEndpointRegistry.getListenerContainers()) {
			ContainerTestUtils.waitForAssignment(container, 1);
		}
	}

	private void sendMessage(String message) throws InterruptedException, ExecutionException, java.util.concurrent.TimeoutException {
		kafkaTemplate.send(TOPIC, message).get(5, TimeUnit.SECONDS);
	}

	private ConsumerRecord<String, String> pollDltRecord(String expectedValue) {
		Properties props = new Properties();
		props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestcontainersSupport.getKafkaBootstrapServers());
		props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-consumer-" + UUID.randomUUID());
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

		try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
			consumer.subscribe(List.of(DLT_TOPIC));

			final ConsumerRecord<String, String>[] found = new ConsumerRecord[1];
			await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
				ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(200));
				for (ConsumerRecord<String, String> record : records) {
					if (expectedValue.equals(record.value())) {
						found[0] = record;
						break;
					}
				}
				assertThat(found[0]).isNotNull();
			});
			return found[0];
		}
	}

	private ConsumerRecord<String, String> pollDltRecordIfExists(String expectedValue, Duration timeout) {
		Properties props = new Properties();
		props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestcontainersSupport.getKafkaBootstrapServers());
		props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-consumer-" + UUID.randomUUID());
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

		long deadlineNanos = System.nanoTime() + timeout.toNanos();
		try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
			consumer.subscribe(List.of(DLT_TOPIC));
			while (System.nanoTime() < deadlineNanos) {
				ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(200));
				for (ConsumerRecord<String, String> record : records) {
					if (expectedValue.equals(record.value())) {
						return record;
					}
				}
			}
			return null;
		}
	}

	private static StockRestoreConsumeCommand withEventId(String eventId) {
		return argThat(command -> command != null && eventId.equals(command.getEventId()));
	}

	private int countDltRecords(String expectedValue, Duration window) {
		Properties props = new Properties();
		props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestcontainersSupport.getKafkaBootstrapServers());
		props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-consumer-" + UUID.randomUUID());
		props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

		int count = 0;
		long deadlineNanos = System.nanoTime() + window.toNanos();
		try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
			consumer.subscribe(List.of(DLT_TOPIC));
			while (System.nanoTime() < deadlineNanos) {
				for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
					if (expectedValue.equals(record.value())) {
						count++;
					}
				}
			}
		}
		return count;
	}

	private String toRelayMessageJson(String eventId) throws JsonProcessingException {
		StockRestoreRequestedPayload payload = StockRestoreRequestedPayload.builder()
			.orderId(1L)
			.items(List.of(
				StockRestoreRequestedPayload.Item.builder()
					.productId(100L)
					.quantity(2)
					.build()
			))
			.build();
		String payloadJson = objectMapper.writeValueAsString(payload);
		OutboxRelayMessage relayMessage = OutboxRelayMessage.builder()
			.eventId(eventId)
			.eventType(OutboxEventType.STOCK_RESTORE_REQUESTED)
			.aggregateType(OutboxAggregateType.ORDER)
			.aggregateId(ORDER_ID)
			.payload(payloadJson)
			.occurredAt(LocalDateTime.now())
			.build();
		return objectMapper.writeValueAsString(relayMessage);
	}
}
