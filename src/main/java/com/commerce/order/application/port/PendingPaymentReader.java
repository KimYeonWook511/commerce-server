package com.commerce.order.application.port;

import java.util.Collection;
import java.util.Map;

public interface PendingPaymentReader {

	/** 주어진 주문 가운데 확인 중인 결제 시도가 있는 주문의 ID와 그 시도의 결제 번호 */
	Map<Long, String> findPendingPaymentNumbers(Collection<Long> orderIds);
}
