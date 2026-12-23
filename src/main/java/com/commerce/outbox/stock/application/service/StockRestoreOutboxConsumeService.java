package com.commerce.outbox.stock.application.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.outbox.domain.ProcessedEvent;
import com.commerce.outbox.domain.ProcessedEventConsumerType;
import com.commerce.outbox.domain.repository.ProcessedEventRepository;
import com.commerce.outbox.stock.application.dto.StockRestoreConsumeCommand;
import com.commerce.stock.application.service.IncreaseStockService;
import com.commerce.stock.domain.StockChangeReason;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class StockRestoreOutboxConsumeService {

	private static final ProcessedEventConsumerType CONSUMER_TYPE = ProcessedEventConsumerType.STOCK_RESTORE;

	private final ProcessedEventRepository processedEventRepository;
	private final IncreaseStockService increaseStockService;

	@Transactional
	public void consume(StockRestoreConsumeCommand command) {
		if (!markProcessed(command.getEventId())) {
			log.info("Skip duplicated stock restore event. eventId={}, consumerType={}",
				command.getEventId(), CONSUMER_TYPE);
			return;
		}

		restoreStock(command);
		log.info("Consumed stock restore event. eventId={}, consumerType={}, orderId={}, itemCount={}",
			command.getEventId(), CONSUMER_TYPE, command.getOrderId(), command.getItems().size());
	}

	private boolean markProcessed(String eventId) {
		if (processedEventRepository.existsByEventIdAndConsumerType(eventId, CONSUMER_TYPE)) {
			return false;
		}
		ProcessedEvent processedEvent = ProcessedEvent.create(eventId, CONSUMER_TYPE);
		processedEventRepository.save(processedEvent);
		return true;
	}

	private void restoreStock(StockRestoreConsumeCommand command) {
		for (StockRestoreConsumeCommand.Item item : command.getItems()) {
			increaseStockService.increase(
				item.getProductId(), item.getQuantity(), StockChangeReason.ORDER_EXPIRED, command.getOrderId());
		}
	}
}
