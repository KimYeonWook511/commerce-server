package com.commerce.order.application.port;

import java.util.Collection;
import java.util.Map;

public interface ProductNameReader {

	/** 상품 이름을 상품 ID로 묶어 돌려준다. 지난 주문에 담긴 상품일 수 있어 삭제된 상품도 포함한다 */
	Map<Long, String> findNamesByIds(Collection<Long> productIds);
}
