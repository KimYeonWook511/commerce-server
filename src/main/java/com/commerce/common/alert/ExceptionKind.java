package com.commerce.common.alert;

import java.util.Objects;
import java.util.stream.Stream;

/** 알림에 싣는 예외 종류. 예외 메시지에는 개인정보가 들어 있을 수 있어 클래스 이름만 쓴다 */
public final class ExceptionKind {

	// 원인 사슬이 A→B→A처럼 돌아도 부른 스레드가 멈추지 않게 한다.
	private static final int MAX_CAUSE_DEPTH = 16;

	private ExceptionKind() {
	}

	/** 예외 클래스 이름. 원인이 있으면 가장 안쪽 원인의 클래스 이름을 괄호에 붙인다 */
	public static String of(Throwable ex) {
		String name = ex.getClass().getSimpleName();
		if (ex.getCause() == null) {
			return name;
		}
		Throwable innermost = causeChain(ex).reduce(ex, (outer, inner) -> inner);
		return name + "(" + innermost.getClass().getSimpleName() + ")";
	}

	/** 예외 자신부터 가장 안쪽 원인까지 */
	static Stream<Throwable> causeChain(Throwable ex) {
		return Stream.iterate(ex, Objects::nonNull, Throwable::getCause).limit(MAX_CAUSE_DEPTH);
	}
}
