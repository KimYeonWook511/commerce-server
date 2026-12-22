package com.commerce.cart.domain.exception;

/**
 * 담기·수량 변경·삭제가 겹친 다른 요청에 졌다. 같은 상품이 먼저 담겼거나, 읽은 뒤 바뀌었거나, 데드락으로 롤백됐다는
 * 뜻이라 usecase가 언제나 잡아 처음부터 다시 한다. 오류 코드를 갖지 않아, 새어 나가면 서버 오류가 된다.
 */
public class CartChangedConcurrentlyException extends RuntimeException {

	private static final String MESSAGE = "장바구니가 겹친 다른 요청으로 바뀌었다";

	public CartChangedConcurrentlyException() {
		super(MESSAGE);
	}

	public CartChangedConcurrentlyException(Throwable cause) {
		super(MESSAGE, cause);
	}
}
