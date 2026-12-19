package com.commerce.order.application.port;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts;

/**
 * 주문 내역이 결제 쪽에서 읽는 사실. 보일 만한 결제 시도는 확인 중이거나 완료됐거나 받아들이지 않은 시도다.
 * 결제 시도의 상태를 내보내지 않고 구분과 환불 요약에 필요한 사실만 준다.
 */
public interface OrderHistoryPaymentReader {

	/**
	 * 회원의 보일 만한 결제 시도가 있는 주문 번호를 큰 것부터 주문마다 한 번씩 {@code limit}개 돌려준다.
	 *
	 * @param beforeOrderId 이보다 작은 번호만 읽는다. null이면 가장 큰 번호부터다
	 */
	List<Long> findVisibleOrderIds(Long memberId, Long beforeOrderId, int limit);

	/** 주문마다의 결제 사실. 보일 만한 결제 시도가 없는 주문은 빠진다 */
	Map<Long, OrderHistoryPaymentFacts> findFactsByOrderIds(Collection<Long> orderIds);
}
