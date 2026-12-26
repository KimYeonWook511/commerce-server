package com.commerce.outbox.stock.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.common.alert.slack.SlackWebhookException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@DisplayName("재고 복구 Slack 알림 어댑터")
class SlackStockRestoreAlertAdapterTest {

	private FakeSlackChannels channels;
	private Logger adapterLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		// 앞서 뜬 컨텍스트가 테스트 프로필의 로그 설정(root WARN)을 남겨도 성공 INFO를 받는다.
		adapterLogger = (Logger)LoggerFactory.getLogger(SlackStockRestoreAlertAdapter.class);
		adapterLogger.setLevel(Level.INFO);
		logs = new ListAppender<>();
		logs.start();
		adapterLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		adapterLogger.detachAppender(logs);
		adapterLogger.setLevel(null);
		channels.close();
	}

	@DisplayName("재고 복구 확인 안 됨 알림은 자기 종류의 주소로만 나가고 INFO 로그가 한 줄 남는다")
	@Test
	void notifyStockRestoreUnconfirmed_sendsTextToItsWebhookAndLogsInfo() {
		new SlackStockRestoreAlertAdapter(channels.sender())
			.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7", "IllegalStateException", true);

		assertThat(channels.onlyTextSentTo(OpsAlertKind.STOCK_RESTORE_UNCONFIRMED))
			.isEqualTo("재고 복구가 확인되지 않았다\n주문 식별자: 10\n이벤트 식별자: evt-1\n위치: stock-restore-events-0@7"
				+ "\n사유: IllegalStateException\nDLT: 남았다\n재고가 돌아왔는지 확인되지 않았으니 손으로 재고를 맞추지 말 것");
		assertThat(infoLogs()).containsExactly("Slack 알림 전송 key=stock-restore-unconfirmed orderId=10 eventId=evt-1"
			+ " location=stock-restore-events-0@7");
	}

	@DisplayName("메시지를 읽지 못했으면 주문 식별자 대신 위치로 찾으라고 싣고, DLT를 끈 설정이면 DLT에 남지 않았다고 싣는다")
	@Test
	void notifyStockRestoreUnconfirmed_whenIdentifiersMissingAndNotDeadLettered_saysSo() {
		new SlackStockRestoreAlertAdapter(channels.sender()).notifyStockRestoreUnconfirmed(null, null,
			"stock-restore-events-2@41", "KafkaConsumeNonRetryableException", false);

		assertThat(channels.onlyTextSentTo(OpsAlertKind.STOCK_RESTORE_UNCONFIRMED))
			.isEqualTo("재고 복구가 확인되지 않았다\n주문 식별자: 읽지 못함(위치로 찾을 것)\n이벤트 식별자: 읽지 못함"
				+ "\n위치: stock-restore-events-2@41\n사유: KafkaConsumeNonRetryableException"
				+ "\nDLT: 남지 않았다(DLT를 끈 설정)\n재고가 돌아왔는지 확인되지 않았으니 손으로 재고를 맞추지 말 것");
	}

	@DisplayName("주소가 비어 있으면 정상으로 끝나고 보냈다는 INFO 로그를 남기지 않는다")
	@Test
	void notifyStockRestoreUnconfirmed_whenUrlBlank_endsWithoutSentLog() {
		SlackStockRestoreAlertAdapter adapter = new SlackStockRestoreAlertAdapter(
			channels.senderWithUrl(OpsAlertKind.STOCK_RESTORE_UNCONFIRMED, ""));

		assertThatCode(() -> adapter.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7",
			"IllegalStateException", true)).doesNotThrowAnyException();

		channels.assertNothingSent();
		assertThat(infoLogs()).isEmpty();
	}

	@DisplayName("보내다 실패하면 전송 실패 예외를 던진다")
	@Test
	void notifyStockRestoreUnconfirmed_whenNot2xx_throws() {
		channels.webhook(OpsAlertKind.STOCK_RESTORE_UNCONFIRMED).respond(500, "");
		SlackStockRestoreAlertAdapter adapter = new SlackStockRestoreAlertAdapter(channels.sender());

		assertThatThrownBy(() -> adapter.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7",
			"IllegalStateException", true))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("stock-restore-unconfirmed");
	}

	private List<String> infoLogs() {
		return logs.list.stream()
			.filter(event -> event.getLevel() == Level.INFO)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}
}
