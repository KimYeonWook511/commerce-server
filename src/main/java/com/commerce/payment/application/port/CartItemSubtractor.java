package com.commerce.payment.application.port;

import java.util.Map;

/**
 * 장바구니 주문의 결제가 완료되면 구매자의 장바구니에서 주문 수량만큼 뺀다. 결제 완료를 확정하는 트랜잭션 안에서만
 * 부른다.
 *
 * <p>같은 입력으로 다시 부르면 다시 뺀다. 결제 시도 하나의 완료로 한 번만 빠지는 것은 완료 확정이 시도마다 한 번만
 * 일어나는 것으로 지킨다.
 */
public interface CartItemSubtractor {

	/**
	 * 그 회원의 그 상품 장바구니 항목만 상품 번호 순으로 잠가 뺀다. 비워지면 지우고, 장바구니에 없는 상품은 건너뛴다.
	 *
	 * @param quantitiesByProductId 상품별 주문 수량
	 */
	void subtract(Long memberId, Map<Long, Integer> quantitiesByProductId);
}
