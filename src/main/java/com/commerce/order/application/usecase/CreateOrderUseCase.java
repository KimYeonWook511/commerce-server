package com.commerce.order.application.usecase;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.port.OrderIdempotencyStore;
import com.commerce.order.application.service.CreateOrderService;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.infrastructure.OrderIdempotencyStoreUnavailableException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class CreateOrderUseCase {

	private final OrderIdempotencyStore orderIdempotencyStore;
	private final CreateOrderService createOrderService;

	@Value("${order.idempotency.ttl-seconds:60}")
	private long idempotencyTtlSeconds;

	public OrderCreateResult createOrder(OrderCreateCommand command) {
		if (!StringUtils.hasText(command.getIdempotencyKey())) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		Long memberId = command.getMemberId();
		String idempotencyKey = command.getIdempotencyKey();
		Duration ttl = Duration.ofSeconds(idempotencyTtlSeconds);

		boolean reserved;
		try {
			reserved = orderIdempotencyStore.reserve(memberId, idempotencyKey, ttl);
		} catch (OrderIdempotencyStoreUnavailableException e) {
			// Redis 장애로 in-flight 차단을 못 한 경우, DB unique 제약 안전망 경로로 fallback.
			// marker 가 생성되지 않았으므로 clear 호출하지 않는다.
			log.warn("멱등성 캐시 장애, DB unique 제약으로 fallback: memberId={}, key={}", memberId, idempotencyKey);
			return createOrderService.execute(command);
		}

		if (!reserved) {
			throw new OrderException(OrderErrorCode.ORDER_IDEMPOTENCY_IN_PROGRESS);
		}

		try {
			return createOrderService.execute(command);
		} finally {
			// UseCase 계층(tx 없음)이므로 finally 는 createOrderService tx 종료 후에 실행된다.
			orderIdempotencyStore.clear(memberId, idempotencyKey);
		}
	}
}
