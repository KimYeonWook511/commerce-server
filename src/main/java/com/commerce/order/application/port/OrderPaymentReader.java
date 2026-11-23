package com.commerce.order.application.port;

import java.util.Collection;
import java.util.Map;

import com.commerce.order.application.port.dto.OrderPaymentSummary;

public interface OrderPaymentReader {

	/** 주문마다 마지막 결제 시도 하나를 주문 ID로 묶어 돌려준다. 결제를 시작하지 않은 주문은 빠진다 */
	Map<Long, OrderPaymentSummary> findLatestByOrderIds(Collection<Long> orderIds);
}
