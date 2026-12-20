package com.commerce.outbox.stock.application.port;

public interface StockRestoreAlertPort {

	/**
	 * 재고가 돌아왔는지 확인되지 않은 복구 메시지를 운영자에게 알린다. 메시지를 읽지 못했으면 {@code orderId}와
	 * {@code eventId}가 없고, 운영자는 {@code location}으로 메시지를 찾는다.
	 *
	 * @param location 원래 토픽·파티션·오프셋을 {@code 토픽-파티션@오프셋} 형식으로
	 * @param reason 실패한 예외의 단순 클래스 이름
	 * @param deadLettered DLT에 남았는지
	 */
	void notifyStockRestoreUnconfirmed(Long orderId, String eventId, String location, String reason,
		boolean deadLettered);
}
