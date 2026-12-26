package com.commerce.common.alert;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.catalina.connector.ClientAbortException;
import org.springframework.beans.ConversionNotSupportedException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import com.commerce.common.alert.slack.SlackAlertSender;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 서버 오류로 끝난 요청을 세어 알린다. 첫 건은 바로 알리고, 그 뒤 10분마다 모인 것을 한 번에 알리며, 10분 동안 모인
 * 것이 없으면 다음 첫 건을 다시 바로 알린다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ServerErrorAlert {

	private static final Duration INTERVAL = Duration.ofMinutes(10);
	private static final int MAX_LISTED_ORIGINS = 5;
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final Clock clock;
	private final OpsAlertExecutor executor;
	private final SlackAlertSender sender;

	private final Object lock = new Object();
	/** 아직 알리지 않은 오류. 없으면 null */
	private Collected collected;
	/** 보내기가 예약돼 있어 새 오류는 모으기만 하면 되는지 */
	private boolean sendPending;

	/**
	 * 오류 하나를 센다. 요청이 틀렸거나 회원이 연결을 끊어 난 것은 세지 않는다. 예외를 던지지 않는다.
	 *
	 * @param address method와 주소 틀. 실제 주소의 값을 넣지 않는다
	 */
	public void record(Throwable ex, String address, String traceId) {
		try {
			if (isBadRequest(ex) || isClientDisconnected(ex)) {
				return;
			}
			Origin origin = new Origin(ExceptionKind.of(ex), address);
			synchronized (lock) {
				Collected one = new Collected(origin, LocalDateTime.now(clock), traceId);
				collected = collected == null ? one : collected.append(one);
				if (!sendPending) {
					executor.execute(this::sendCollected);
					sendPending = true;
				}
			}
		} catch (RuntimeException failure) {
			log.warn("서버 오류 알림 집계 실패", failure);
		}
	}

	private void sendCollected() {
		Collected batch;
		synchronized (lock) {
			if (collected == null) {
				sendPending = false;
				return;
			}
			batch = collected;
			collected = null;
		}
		try {
			sender.send(OpsAlertKind.SERVER_ERROR, batch.toText());
		} catch (RuntimeException ex) {
			synchronized (lock) {
				collected = collected == null ? batch : batch.append(collected);
			}
			log.error("서버 오류 알림 전송 실패", ex);
		} finally {
			executor.schedule(this::sendCollected, INTERVAL);
		}
	}

	/** Spring이 4xx로 분류하는 예외인지. {@link ConversionNotSupportedException}은 서버의 변환기가 없는 것이라 뺀다 */
	private static boolean isBadRequest(Throwable ex) {
		if (ex instanceof ErrorResponse response) {
			return response.getStatusCode().is4xxClientError();
		}
		return ex instanceof TypeMismatchException && !(ex instanceof ConversionNotSupportedException);
	}

	/** 타입으로만 가른다. "connection reset" 같은 문구는 DB 연결이 끊긴 예외에도 있다 */
	private static boolean isClientDisconnected(Throwable ex) {
		return ExceptionKind.causeChain(ex).anyMatch(
			cause -> cause instanceof AsyncRequestNotUsableException || cause instanceof ClientAbortException);
	}

	private record Origin(String exceptionKind, String address) {
	}

	/** 한 알림에 담길 오류들 */
	private static final class Collected {

		private final Map<Origin, Integer> counts = new LinkedHashMap<>();
		private LocalDateTime firstAt;
		private String lastTraceId;

		private Collected(Origin origin, LocalDateTime at, String traceId) {
			counts.put(origin, 1);
			firstAt = at;
			lastTraceId = traceId;
		}

		/** 자신보다 나중에 모인 것을 더한다 */
		private Collected append(Collected later) {
			later.counts.forEach((origin, count) -> counts.merge(origin, count, Integer::sum));
			if (later.firstAt.isBefore(firstAt)) {
				firstAt = later.firstAt;
			}
			lastTraceId = later.lastTraceId;
			return this;
		}

		private String toText() {
			int total = counts.values().stream().mapToInt(Integer::intValue).sum();
			List<Map.Entry<Origin, Integer>> listed = counts.entrySet().stream()
				.sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
				.limit(MAX_LISTED_ORIGINS)
				.toList();

			StringBuilder text = new StringBuilder("서버 오류가 났다\n")
				.append(TIME.format(firstAt)).append("부터 ").append(total).append("건\n");
			listed.forEach(entry -> text.append("- ").append(entry.getValue()).append("건 ")
				.append(entry.getKey().address()).append(' ')
				.append(entry.getKey().exceptionKind()).append('\n'));
			if (counts.size() > listed.size()) {
				text.append("- 그 밖 ").append(counts.size() - listed.size()).append("종\n");
			}
			return text.append("마지막 traceId: ").append(lastTraceId).toString();
		}
	}
}
