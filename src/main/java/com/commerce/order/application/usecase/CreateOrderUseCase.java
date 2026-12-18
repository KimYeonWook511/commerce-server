package com.commerce.order.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.service.CreateOrderService;
import com.commerce.order.domain.exception.DuplicateOrderAttemptException;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;

import lombok.RequiredArgsConstructor;

/**
 * 주문 생성이 경합에 지면 이긴 쪽이 커밋한 상태로 처음부터 다시 판정한다. 같은 주문 멱등 키면 이긴 주문을,
 * 다른 키나 승인 직전 쓰기가 이긴 경우는 진행 중인 주문이 있다는 거부를 받는다.
 */
@Component
@RequiredArgsConstructor
public class CreateOrderUseCase {

	private final CreateOrderService createOrderService;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	public OrderCreateResult createOrder(OrderCreateCommand command) {
		if (!StringUtils.hasText(command.getIdempotencyKey())) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		return contentionRetry.run("주문 생성",
			() -> createOrderService.execute(command, LocalDateTime.now(clock)),
			CreateOrderUseCase::isLoss, CreateOrderUseCase::exhausted);
	}

	/**
	 * 같은 회원의 다른 주문 생성이 진행 중 자리나 주문 멱등 키를 먼저 잡았거나, 옛 주문의 만료가 주문·결제 행
	 * 버전에서 졌다. 결제 행 충돌은 만료가 바꾸지 않고 내보내는 Spring 예외 그대로 온다.
	 */
	private static boolean isLoss(RuntimeException ex) {
		return ex instanceof DuplicateOrderAttemptException
			|| ex instanceof OptimisticLockingFailureException
			|| ex instanceof OrderException orderException
			&& orderException.getErrorCode() == OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED;
	}

	private static RuntimeException exhausted(RuntimeException lastLoss) {
		return new OrderException(OrderErrorCode.ORDER_CREATE_CONTENTION_EXHAUSTED, lastLoss);
	}
}
