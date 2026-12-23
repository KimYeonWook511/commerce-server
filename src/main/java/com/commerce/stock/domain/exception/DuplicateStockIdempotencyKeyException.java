package com.commerce.stock.domain.exception;

/**
 * 같은 운영자의 같은 재고 멱등 키가 묶인 다른 재고 변경이 먼저 커밋했다. 늘리기·줄이기가 언제나 잡아 처음부터 다시
 * 판정한다.
 *
 * <p>무결성 위반 중 이것만 골라내려면 타입이 필요하다. 번역은 제약 이름을 볼 수 있는 persistence adapter가
 * 한다. 오류 코드를 갖지 않는 것은 새어 나갔을 때 계약에 없는 응답이 아니라 서버 오류가 되게 하려는 것이다.
 */
public class DuplicateStockIdempotencyKeyException extends RuntimeException {

	public DuplicateStockIdempotencyKeyException() {
		super("재고 멱등 키의 유일 제약에 부딪혔다");
	}
}
