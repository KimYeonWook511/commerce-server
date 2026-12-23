package com.commerce.outbox.stock.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.alert.ManualOpsAlertExecutor;
import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.outbox.domain.OutboxAggregateType;
import com.commerce.outbox.domain.OutboxEventType;
import com.commerce.outbox.domain.OutboxPublishTarget;
import com.commerce.outbox.domain.repository.OutboxEventRepository;
import com.commerce.outbox.stock.application.dto.OutboxPublishResult;
import com.commerce.outbox.stock.application.usecase.StockRestoreOutboxRelayUseCase;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** 메시지를 보내는 회차를 실제 알림 부품과 함께 돌려, 무엇을 보내기의 성공과 실패로 세는지 본다 */
@DisplayName("재고 복구 메시지 보내기 실패 알림")
@ExtendWith(MockitoExtension.class)
class StockRestorePublishFailureAlertTest {

	private static final OpsAlertKind KIND = OpsAlertKind.STOCK_RESTORE_PUBLISH_FAILURE;
	private static final OutboxEventType EVENT_TYPE = OutboxEventType.STOCK_RESTORE_REQUESTED;
	private static final long OUTBOX_ID = 1L;

	@Mock
	private KafkaTemplate<String, String> kafkaTemplate;

	@Mock
	private OutboxEventRepository outboxEventRepository;

	@Spy
	private ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();

	private final ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(at("10:00:00"));
	private FakeSlackChannels channels;
	private SustainedFailureAlert alert;
	private StockRestoreOutboxRelayUseCase relay;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		alert = new SustainedFailureAlert(executor.clock(), executor, channels.sender());
		StockRestoreKafkaEventProducer producer =
			new StockRestoreKafkaEventProducer(kafkaTemplate, objectMapper, alert);
		ReflectionTestUtils.setField(producer, "topic", "stock-restore-events");
		ReflectionTestUtils.setField(producer, "sendTimeoutMillis", 5000L);
		relay = new StockRestoreOutboxRelayUseCase(outboxEventRepository, producer);
		ReflectionTestUtils.setField(relay, "batchSize", 100);
		ReflectionTestUtils.setField(relay, "retryBaseSeconds", 30L);
		ReflectionTestUtils.setField(relay, "retryMaxSeconds", 3600L);

		OutboxPublishTarget target = publishTarget();
		lenient().when(outboxEventRepository.findPendingPublishTargets(eq(EVENT_TYPE), anyInt()))
			.thenReturn(List.of(target));
		lenient().when(outboxEventRepository.markPublishingFromPending(anyLong(), eq(EVENT_TYPE))).thenReturn(1);
		lenient().when(outboxEventRepository.markSent(anyLong(), eq(EVENT_TYPE))).thenReturn(1);
	}

	@AfterEach
	void tearDown() {
		channels.close();
	}

	@DisplayName("하나도 보내지 못한 채 3분이 지나 또 실패하면 처음 실패한 시각과 마지막 예외 종류를 자기 주소로 알린다")
	@Test
	void publish_whenFailingOverThreeMinutes_alerts() {
		kafkaDown();
		runRoundAt("10:00:00");
		runRoundAt("10:02:59");
		channels.assertNothingSent();

		runRoundAt("10:03:30");

		assertThat(channels.onlyTextSentTo(KIND)).isEqualTo("""
			재고 복구 메시지를 Kafka로 보내지 못한다
			2026-12-23 10:00:00부터, 마지막 예외 ExecutionException(TimeoutException)""");
	}

	@DisplayName("메시지 하나를 보내면 이어지는 실패가 끝난다")
	@Test
	void publish_whenOneMessageSent_endsFailure() {
		kafkaDown();
		runRoundAt("10:00:00");
		kafkaUp();
		runRoundAt("10:02:00");
		kafkaDown();
		runRoundAt("10:04:00");

		channels.assertNothingSent();
	}

	@DisplayName("보낼 메시지가 없던 회차는 이어지는 실패를 끝내지 않는다")
	@Test
	void publishPendingEvents_whenNoTargets_keepsFailure() {
		OutboxPublishTarget target = publishTarget();
		kafkaDown();
		runRoundAt("10:00:00");

		given(outboxEventRepository.findPendingPublishTargets(eq(EVENT_TYPE), anyInt())).willReturn(List.of());
		runRoundAt("10:01:00");
		runRoundAt("10:03:20");
		channels.assertNothingSent();

		given(outboxEventRepository.findPendingPublishTargets(eq(EVENT_TYPE), anyInt())).willReturn(List.of(target));
		runRoundAt("10:03:30");

		assertThat(channels.onlyTextSentTo(KIND)).contains("2026-12-23 10:00:00부터");
	}

	@DisplayName("Kafka로 보냈으면 DB에 보냄을 표시하다 실패해도 보내기 성공으로 센다")
	@Test
	void publish_whenMarkSentFails_countsAsSuccess() {
		kafkaDown();
		runRoundAt("10:00:00");
		kafkaUp();
		willThrow(new QueryTimeoutException("DB")).given(outboxEventRepository).markSent(OUTBOX_ID, EVENT_TYPE);
		assertThat(runRoundAt("10:02:00").getFailedCount()).isEqualTo(1);
		kafkaDown();
		runRoundAt("10:04:00");

		channels.assertNothingSent();
	}

	@DisplayName("메시지를 만들다 난 실패는 보내기의 성공으로도 실패로도 세지 않는다")
	@Test
	void publish_whenSerializationFails_isNotCounted() throws Exception {
		kafkaDown();
		runRoundAt("10:00:00");

		willThrow(new JsonProcessingException("serialize failed") {}).given(objectMapper).writeValueAsString(any());
		assertThat(runRoundAt("10:03:30").getFailedCount()).isEqualTo(1);
		channels.assertNothingSent();

		willReturn("{}").given(objectMapper).writeValueAsString(any());
		runRoundAt("10:03:40");

		assertThat(channels.onlyTextSentTo(KIND)).contains("2026-12-23 10:00:00부터");
	}

	@DisplayName("세다가 예외가 나도 보낸 메시지는 보냄으로, 못 보낸 메시지는 실패로 표시되고 난 예외는 WARN 로그로 남는다")
	@Test
	void publish_whenCountingFails_keepsMessageStatus() {
		ReflectionTestUtils.setField(alert, "ongoingFailures", mock(Map.class, invocation -> {
			throw new IllegalStateException("집계 고장");
		}));
		Logger logger = (Logger)LoggerFactory.getLogger(SustainedFailureAlert.class);
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		logs.start();
		logger.addAppender(logs);
		try {
			kafkaUp();
			assertThat(runRoundAt("10:00:00").getPublishedCount()).isEqualTo(1);
			then(outboxEventRepository).should().markSent(OUTBOX_ID, EVENT_TYPE);
			then(outboxEventRepository).should(never()).markFailed(anyLong(), any(), anyString(), any());

			kafkaDown();
			assertThat(runRoundAt("10:00:10").getFailedCount()).isEqualTo(1);
			then(outboxEventRepository).should().markFailed(OUTBOX_ID, EVENT_TYPE,
				"Failed to publish outbox event", at("10:00:40"));
		} finally {
			logger.detachAppender(logs);
		}

		assertThat(logs.list).hasSize(2).allSatisfy(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getThrowableProxy().getMessage()).isEqualTo("집계 고장");
		});
	}

	private OutboxPublishResult runRoundAt(String time) {
		executor.advanceTo(at(time));
		OutboxPublishResult result = relay.publishPendingEvents(at(time));
		executor.runPending();
		return result;
	}

	private void kafkaDown() {
		CompletableFuture<SendResult<String, String>> failed =
			CompletableFuture.failedFuture(new TimeoutException("kafka timeout"));
		given(kafkaTemplate.send(anyString(), anyString(), anyString())).willReturn(failed);
	}

	private void kafkaUp() {
		given(kafkaTemplate.send(anyString(), anyString(), anyString()))
			.willReturn(CompletableFuture.completedFuture(null));
	}

	private static OutboxPublishTarget publishTarget() {
		OutboxPublishTarget target = mock(OutboxPublishTarget.class);
		lenient().when(target.getId()).thenReturn(OUTBOX_ID);
		lenient().when(target.getEventId()).thenReturn("01ARZ3NDEKTSV4RRFFQ69G5FAV");
		lenient().when(target.getEventType()).thenReturn(EVENT_TYPE);
		lenient().when(target.getAggregateType()).thenReturn(OutboxAggregateType.ORDER);
		lenient().when(target.getAggregateId()).thenReturn(1L);
		lenient().when(target.getPayload()).thenReturn("{\"orderId\":1}");
		lenient().when(target.getCreatedAt()).thenReturn(at("09:59:00"));
		return target;
	}

	private static LocalDateTime at(String time) {
		return LocalDateTime.parse("2026-12-23T" + time);
	}
}
