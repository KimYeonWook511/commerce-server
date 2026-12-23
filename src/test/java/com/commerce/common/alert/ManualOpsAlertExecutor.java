package com.commerce.common.alert;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 테스트가 시각을 직접 움직이는 알림 실행기. 맡은 일은 {@link #runPending()}이나 {@link #advanceTo}를 부를 때만, 부른
 * 스레드에서 시각 순서로 돈다. 알림을 세는 부품에는 {@link #clock()}을 함께 넣는다.
 */
public class ManualOpsAlertExecutor extends OpsAlertExecutor {

	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	private final List<Task> tasks = new ArrayList<>();
	private Instant now;

	public ManualOpsAlertExecutor(LocalDateTime startAt) {
		now = startAt.atZone(ZONE).toInstant();
	}

	@Override
	public synchronized void execute(Runnable task) {
		tasks.add(new Task(now, task));
	}

	@Override
	public synchronized void schedule(Runnable task, Duration delay) {
		tasks.add(new Task(now.plus(delay), task));
	}

	/** 지금 시각에 돌 일을 돌린다 */
	public void runPending() {
		runUntil(now);
	}

	/** 시각을 옮기며 그 사이에 돌 일을 제 시각에 돌린다 */
	public void advanceTo(LocalDateTime time) {
		runUntil(time.atZone(ZONE).toInstant());
	}

	public void advance(Duration duration) {
		runUntil(now.plus(duration));
	}

	public Clock clock() {
		return new Clock() {
			@Override
			public ZoneId getZone() {
				return ZONE;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return Clock.fixed(now, zone);
			}

			@Override
			public Instant instant() {
				return now;
			}
		};
	}

	private void runUntil(Instant until) {
		for (Optional<Task> due = nextDue(until); due.isPresent(); due = nextDue(until)) {
			Task task = due.get();
			tasks.remove(task);
			if (task.at().isAfter(now)) {
				now = task.at();
			}
			task.runnable().run();
		}
		now = until;
	}

	private Optional<Task> nextDue(Instant until) {
		return tasks.stream()
			.filter(task -> !task.at().isAfter(until))
			.min(Comparator.comparing(Task::at));
	}

	private record Task(Instant at, Runnable runnable) {
	}
}
