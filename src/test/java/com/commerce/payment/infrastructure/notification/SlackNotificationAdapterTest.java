package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.LocalDateTime;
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

/** 가짜 webhook 서버로 어댑터를 불러, 결제의 알림마다 자기 종류의 주소로 정해진 문구가 나가는지 본다. */
@DisplayName("결제 Slack 알림 어댑터")
class SlackNotificationAdapterTest {

	private static final String REASON = "확인 중으로 1시간이 지났다";

	private FakeSlackChannels channels;
	private Logger adapterLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		// 앞서 뜬 컨텍스트가 테스트 프로필의 로그 설정(root WARN)을 남겨도 성공 INFO를 받는다.
		adapterLogger = (Logger)LoggerFactory.getLogger(SlackNotificationAdapter.class);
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

	@DisplayName("수동 검토 알림은 수동 검토 주소로만 나가고 INFO 로그가 한 줄 남는다")
	@Test
	void notifyManualReviewRequired_sendsTextToItsWebhookAndLogsInfo() {
		adapter().notifyManualReviewRequired(10L, "P-1", REASON);

		assertThat(channels.onlyTextSentTo(OpsAlertKind.MANUAL_REVIEW))
			.isEqualTo("수동 검토가 필요하다\n주문 식별자: 10\n결제 번호: P-1\n사유: " + REASON);
		assertThat(infoLogs()).containsExactly("Slack 알림 전송 key=manual-review orderId=10 paymentNumber=P-1");
	}

	@DisplayName("대사 밀림 알림은 대사 밀림 주소로만 나가고 INFO 로그가 한 줄 남는다")
	@Test
	void notifyReconcileBacklog_sendsTextToItsWebhookAndLogsInfo() {
		adapter().notifyReconcileBacklog("결제 대사", 501, 500);

		assertThat(channels.onlyTextSentTo(OpsAlertKind.RECONCILE_BACKLOG))
			.isEqualTo("대사가 밀렸다\n대상: 결제 대사\n대상 수: 501\n임계: 500");
		assertThat(infoLogs()).containsExactly("Slack 알림 전송 key=reconcile-backlog subject=결제 대사 targetCount=501");
	}

	@DisplayName("결제사 인증 실패 알림은 결제사 키 인증 실패 주소로만 나가고 INFO 로그가 한 줄 남는다")
	@Test
	void notifyPgAuthFailure_sendsTextToItsWebhookAndLogsInfo() {
		adapter().notifyPgAuthFailure("UNAUTHORIZED_KEY", LocalDateTime.of(2026, 12, 11, 9, 30));

		assertThat(channels.onlyTextSentTo(OpsAlertKind.PG_AUTH_FAILURE))
			.isEqualTo("결제사 인증 실패가 이어진다\n결제사 코드: UNAUTHORIZED_KEY\n처음 받은 시각: 2026-12-11T09:30"
				+ "\n결제사 시크릿 키 설정을 확인해야 한다");
		assertThat(infoLogs()).containsExactly("Slack 알림 전송 key=pg-auth-failure pgCode=UNAUTHORIZED_KEY");
	}

	@DisplayName("두 번 취소된 채 완료된 환불의 알림은 두 번 취소된 환불 주소로만 나가고 INFO 로그가 한 줄 남는다")
	@Test
	void notifyRefundCompleted_sendsTextToItsWebhookAndLogsInfo() {
		adapter().notifyRefundCompleted(10L, "P-1", "RF-key");

		assertThat(channels.onlyTextSentTo(OpsAlertKind.REFUND_DOUBLE_CANCELED))
			.isEqualTo("환불이 결제사에서 두 번 취소된 채 완료됐다\n주문 식별자: 10\n결제 번호: P-1\n환불 키: RF-key"
				+ "\n구매자에게서 한 번 몫을 돌려받아야 한다");
		assertThat(infoLogs()).containsExactly(
			"Slack 알림 전송 key=refund-double-canceled orderId=10 paymentNumber=P-1 refundKey=RF-key");
	}

	@DisplayName("주소가 비어 있으면 정상으로 끝나고 보냈다는 INFO 로그를 남기지 않는다")
	@Test
	void notifyManualReviewRequired_whenUrlBlank_endsWithoutSentLog() {
		SlackNotificationAdapter adapter = new SlackNotificationAdapter(
			channels.senderWithUrl(OpsAlertKind.MANUAL_REVIEW, ""));

		assertThatCode(() -> adapter.notifyManualReviewRequired(10L, "P-1", REASON)).doesNotThrowAnyException();

		channels.assertNothingSent();
		assertThat(infoLogs()).isEmpty();
	}

	@DisplayName("보내다 실패하면 전송 실패 예외를 던지고 보냈다는 INFO 로그를 남기지 않는다")
	@Test
	void notifyManualReviewRequired_whenNot2xx_throws() {
		channels.webhook(OpsAlertKind.MANUAL_REVIEW).respond(500, "");

		assertThatThrownBy(() -> adapter().notifyManualReviewRequired(10L, "P-1", REASON))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("manual-review");
		assertThat(infoLogs()).isEmpty();
	}

	private SlackNotificationAdapter adapter() {
		return new SlackNotificationAdapter(channels.sender());
	}

	private List<String> infoLogs() {
		return logs.list.stream()
			.filter(event -> event.getLevel() == Level.INFO)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}
}
