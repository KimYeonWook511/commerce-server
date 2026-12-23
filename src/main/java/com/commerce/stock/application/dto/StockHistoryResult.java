package com.commerce.stock.application.dto;

import java.time.OffsetDateTime;
import java.time.ZoneId;

import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * 재고 변경 이력의 한 줄.
 *
 * @param changedAt      그 재고 변경이 처리된 때. 시간대를 붙여 낸다
 * @param changeQuantity 늘면 양수, 줄면 음수
 * @param stockQuantity  바뀐 뒤 재고 수량
 * @param operator       바꾼 운영자. 주문 사유면 null이다
 * @param orderId        바꾼 주문의 번호. 운영자 사유면 null이다
 */
public record StockHistoryResult(
	@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX")
	OffsetDateTime changedAt,
	int changeQuantity,
	int stockQuantity,
	StockChangeReason reason,
	String memo,
	Operator operator,
	Long orderId
) {

	public record Operator(Long memberId, String username) {
	}

	public static StockHistoryResult from(StockHistory history, String operatorUsername) {
		Long operatorMemberId = history.getOperatorMemberId();
		return new StockHistoryResult(
			history.getCreatedAt().atZone(ZoneId.systemDefault()).toOffsetDateTime(),
			history.getQuantityChange(),
			history.getStockQuantity(),
			history.getReason(),
			history.getMemo(),
			operatorMemberId == null ? null : new Operator(operatorMemberId, operatorUsername),
			history.getOrderId()
		);
	}
}
