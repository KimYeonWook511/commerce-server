package com.commerce.payment.domain.exception;

/**
 * 결제 테이블의 유일 제약에 부딪혔다. 활성 자리든 회원 멱등키든 결제 번호든 같은 자리를 다른 요청이 먼저
 * 잡았다는 뜻이라, 결제 시작이 언제나 잡아 처음부터 다시 판정한다.
 *
 * <p>무결성 위반 중 이것만 골라내려면 타입이 필요하다. 번역은 제약 이름을 볼 수 있는 persistence adapter가
 * 한다. 오류 코드를 갖지 않는 것은 새어 나갔을 때 계약에 없는 응답이 아니라 서버 오류가 되게 하려는 것이다.
 */
public class DuplicatePaymentAttemptException extends RuntimeException {

	public DuplicatePaymentAttemptException() {
		super("결제 테이블의 유일 제약에 부딪혔다");
	}
}
