package com.commerce.order.application.port;

import java.util.Map;

import com.commerce.order.application.port.dto.OrderPaymentSummary;

public interface OrderPaymentReader {

	/**
	 * 주문마다 마지막 결제 시도 하나를 주문 ID로 묶어 돌려준다. 결제를 시작하지 않은 주문은 빠진다.
	 *
	 * @param unpayableByOrderId 읽을 주문 ID마다 그 주문을 결제할 수 없는지. 마지막 시도가 결제 대기일 때 그 상태를 가르는 데만 쓴다
	 */
	Map<Long, OrderPaymentSummary> findLatestByOrderIds(Map<Long, Boolean> unpayableByOrderId);
}
