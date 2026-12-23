package com.commerce.common.alert;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.commerce.common.alert.slack.SlackAlertSender;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 성공 없이 이어지는 실패를 알린다. 처음 실패한 때부터 3분이 지난 뒤의 실패에서 알리고, 계속 이어지면 1시간마다 다시
 * 알린다. 한 번 성공하면 이어짐이 끝난다.
 *
 * <p>알림 하나에 같은 종류에서 실패가 이어지는 이름을 모두 모은다. 장애 하나에 알림이 여러 번 나가지 않게 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SustainedFailureAlert {

	private static final Duration ALERT_AFTER = Duration.ofMinutes(3);
	private static final Duration REALERT_INTERVAL = Duration.ofHours(1);
	private static final Duration RESEND_AFTER = Duration.ofMinutes(1);
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final Clock clock;
	private final OpsAlertExecutor executor;
	private final SlackAlertSender sender;

	private final Object lock = new Object();
	/** 알림 종류마다, 실패가 이어지는 이름을 처음 실패한 순서로 둔다 */
	private final Map<OpsAlertKind, Map<String, OngoingFailure>> ongoingFailures = new EnumMap<>(OpsAlertKind.class);

	/** 예외로 끝난 실패를 센다. 예외를 던지지 않는다 */
	public void recordFailure(OpsAlertKind kind, String name, Throwable ex) {
		recordFailure(kind, name, ExceptionKind.of(ex));
	}

	/**
	 * 실패를 센다. 예외를 던지지 않는다.
	 *
	 * @param failureKind 예외 종류나 종료 코드. 알림에 그대로 실리므로 예외 메시지를 넣지 않는다
	 */
	public void recordFailure(OpsAlertKind kind, String name, String failureKind) {
		try {
			synchronized (lock) {
				LocalDateTime now = LocalDateTime.now(clock);
				Map<String, OngoingFailure> failures =
					ongoingFailures.computeIfAbsent(kind, key -> new LinkedHashMap<>());
				OngoingFailure failure = failures.computeIfAbsent(name, key -> new OngoingFailure(now));
				failure.lastFailureKind = failureKind;
				if (now.isBefore(failure.nextAlertAt)) {
					return;
				}
				String text = toText(kind, failures);
				List<OngoingFailure> alerted = List.copyOf(failures.values());
				// 맡기기 전에 적어, 동시에 들어온 다른 실패가 또 맡기지 않게 한다.
				alerted.forEach(each -> each.nextAlertAt = now.plus(REALERT_INTERVAL));
				executor.execute(() -> send(kind, text, alerted));
			}
		} catch (RuntimeException ex) {
			logRecordFailed(kind, name, ex);
		}
	}

	/** 성공을 받아 이어지는 실패를 끝낸다. 예외를 던지지 않는다 */
	public void recordSuccess(OpsAlertKind kind, String name) {
		try {
			synchronized (lock) {
				Map<String, OngoingFailure> failures = ongoingFailures.get(kind);
				if (failures != null) {
					failures.remove(name);
				}
			}
		} catch (RuntimeException ex) {
			logRecordFailed(kind, name, ex);
		}
	}

	private void send(OpsAlertKind kind, String text, List<OngoingFailure> alerted) {
		try {
			sender.send(kind, text);
		} catch (RuntimeException ex) {
			synchronized (lock) {
				LocalDateTime resendAt = LocalDateTime.now(clock).plus(RESEND_AFTER);
				alerted.forEach(failure -> failure.nextAlertAt = resendAt);
			}
			log.error("이어지는 실패 알림 전송 실패 key={}", kind.key(), ex);
		}
	}

	private static void logRecordFailed(OpsAlertKind kind, String name, RuntimeException ex) {
		log.warn("이어지는 실패 알림 집계 실패 key={} name={}", kind.key(), name, ex);
	}

	private static String toText(OpsAlertKind kind, Map<String, OngoingFailure> failures) {
		return failures.entrySet().stream()
			.map(entry -> label(kind, entry.getKey()) + TIME.format(entry.getValue().firstFailedAt)
				+ "부터, 마지막 예외 " + entry.getValue().lastFailureKind)
			.collect(Collectors.joining("\n", headline(kind) + "\n", ""));
	}

	private static String headline(OpsAlertKind kind) {
		return switch (kind) {
			case SCHEDULED_JOB_FAILURE -> "정기 작업이 계속 실패한다";
			case STOCK_RESTORE_PUBLISH_FAILURE -> "재고 복구 메시지를 Kafka로 보내지 못한다";
			case LOGIN_STORE_FAILURE -> "로그인 저장소에 닿지 못한다";
			default -> throw new IllegalArgumentException("이어지는 실패로 알리지 않는 종류 key=" + kind.key());
		};
	}

	/** 이름이 여럿인 종류는 정기 작업뿐이라 거기에만 이름을 싣는다 */
	private static String label(OpsAlertKind kind, String name) {
		return kind == OpsAlertKind.SCHEDULED_JOB_FAILURE ? "- " + name + ": " : "";
	}

	/** 이어지는 실패 하나. 모든 필드는 {@link #lock} 안에서만 읽고 쓴다 */
	private static final class OngoingFailure {

		private final LocalDateTime firstFailedAt;
		private LocalDateTime nextAlertAt;
		private String lastFailureKind;

		private OngoingFailure(LocalDateTime firstFailedAt) {
			this.firstFailedAt = firstFailedAt;
			this.nextAlertAt = firstFailedAt.plus(ALERT_AFTER);
		}
	}
}
