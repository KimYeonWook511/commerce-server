package com.commerce.order.domain.exception;

/**
 * 주문 테이블의 진행 중 자리나 회원의 주문 멱등 키 유일 제약에 부딪혔다. 같은 회원의 다른 주문 생성이 먼저
 * 커밋했다는 뜻이라, 주문 생성이 언제나 잡아 처음부터 다시 판정한다.
 *
 * <p>무결성 위반 중 이것만 골라내려면 타입이 필요하다. 번역은 제약 이름을 볼 수 있는 persistence adapter가
 * 한다. 오류 코드를 갖지 않는 것은 새어 나갔을 때 계약에 없는 응답이 아니라 서버 오류가 되게 하려는 것이다.
 */
public class DuplicateOrderAttemptException extends RuntimeException {

	public DuplicateOrderAttemptException() {
		super("주문 테이블의 유일 제약에 부딪혔다");
	}
}
