package com.commerce.common.alert;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * 운영자 알림을 보내는 스레드 하나. 요청 스레드와 정기 작업 스레드가 Slack의 답을 기다리지 않게 한다.
 *
 * <p>안에 든 실행기는 스프링 빈으로 등록하지 않는다. 등록하면 풀을 지정하지 않은 정기 작업이 어느 풀에서 돌지가
 * 달라진다.
 */
@Component
public class OpsAlertExecutor {

	private final ScheduledExecutorService executor =
		Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("ops-alert").factory());

	/** 바로 실행한다. 부른 스레드는 기다리지 않는다 */
	public void execute(Runnable task) {
		executor.execute(task);
	}

	/** {@code delay} 뒤에 한 번 실행한다 */
	public void schedule(Runnable task, Duration delay) {
		executor.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
	}

	/** 남은 알림을 기다리지 않는다 */
	@PreDestroy
	void shutdown() {
		executor.shutdownNow();
	}
}
