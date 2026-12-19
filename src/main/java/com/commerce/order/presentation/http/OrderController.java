package com.commerce.order.presentation.http;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.security.annotation.AuthenticatedMemberId;
import com.commerce.common.ApiResponse;
import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.order.application.usecase.AbandonOrderUseCase;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.application.dto.InProgressOrderResult;
import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.presentation.http.request.OrderCancelRequest;
import com.commerce.order.presentation.http.request.OrderCreateRequest;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/orders")
public class OrderController {

	/**
	 * 멱등키 길이 상한. 넘으면 잘라 담지 않고 거절한다 — 앞부분이 같고 뒤만 다른 두 요청이 하나로 접히면
	 * 뒤 요청이 앞 요청의 결과를 받는다.
	 */
	private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 64;

	private static final int DEFAULT_PAGE_SIZE = 20;
	private static final int MAX_PAGE_SIZE = 50;

	private final CreateOrderUseCase createOrderUseCase;
	private final CancelOrderUseCase cancelOrderUseCase;
	private final AbandonOrderUseCase abandonOrderUseCase;
	private final OrderQueryService orderQueryService;

	@GetMapping
	public ResponseEntity<ApiResponse<OrderListResult>> getMyOrders(
		@AuthenticatedMemberId Long memberId,
		@RequestParam(required = false) String cursor,
		@RequestParam(required = false) String size
	) {
		Long beforeOrderId = cursor == null ? null : positiveNumber(cursor);
		int pageSize = size == null ? DEFAULT_PAGE_SIZE : pageSize(size);
		return ResponseEntity.ok(ApiResponse.of(orderQueryService.getMyOrders(memberId, beforeOrderId, pageSize)));
	}

	@GetMapping("/in-progress")
	public ResponseEntity<ApiResponse<InProgressOrderResult>> getInProgressOrder(
		@AuthenticatedMemberId Long memberId
	) {
		return ResponseEntity.ok(ApiResponse.of(orderQueryService.getInProgressOrder(memberId)));
	}

	@GetMapping("/{orderId}")
	public ResponseEntity<ApiResponse<OrderHistoryDetailResult>> getMyOrder(
		@AuthenticatedMemberId Long memberId,
		@PathVariable String orderId
	) {
		return ResponseEntity.ok(ApiResponse.of(orderQueryService.getMyOrder(memberId, positiveNumber(orderId))));
	}

	@PostMapping
	public ResponseEntity<ApiResponse<OrderCreateResult>> createOrder(
		@AuthenticatedMemberId Long memberId,
		@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
		@Valid @RequestBody OrderCreateRequest request
	) {
		// 헤더가 없을 때도 ApiResponse 형태로 답하려고 required=false 로 받아 여기서 검증한다.
		if (!StringUtils.hasText(idempotencyKey) || idempotencyKey.length() > IDEMPOTENCY_KEY_MAX_LENGTH) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
		List<OrderCreateItem> items = request.getItems().stream()
			.map(item -> OrderCreateItem.builder()
				.productId(item.getProductId())
				.quantity(item.getQuantity())
				.build())
			.toList();
		if (items.stream().map(OrderCreateItem::getProductId).distinct().count() != items.size()) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		OrderCreateCommand command = OrderCreateCommand.builder()
			.memberId(memberId)
			.idempotencyKey(idempotencyKey)
			.items(items)
			.expectedAmount(request.getExpectedAmount())
			.orderSource(OrderSource.valueOf(request.getOrderSource()))
			.build();
		OrderCreateResult result = createOrderUseCase.createOrder(command);

		return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.of(result));
	}

	@PostMapping("/{orderId}/cancel")
	public ResponseEntity<ApiResponse<OrderCancelResult>> cancelOrder(
		@AuthenticatedMemberId Long memberId,
		@PathVariable String orderId,
		@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
		@Valid @RequestBody(required = false) OrderCancelRequest request
	) {
		// 헤더가 없을 때도 ApiResponse 형태로 답하려고 required=false 로 받아 여기서 검증한다.
		if (!StringUtils.hasText(idempotencyKey) || idempotencyKey.length() > IDEMPOTENCY_KEY_MAX_LENGTH) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		OrderCancelResult result = cancelOrderUseCase.cancel(
			memberId, positiveNumber(orderId), idempotencyKey, cancelLines(request));
		return ResponseEntity.status(HttpStatus.OK).body(ApiResponse.of(result));
	}

	@PostMapping("/{orderId}/abandon")
	public ResponseEntity<ApiResponse<OrderAbandonResult>> abandonOrder(
		@AuthenticatedMemberId Long memberId,
		@PathVariable String orderId
	) {
		return ResponseEntity.ok(ApiResponse.of(abandonOrderUseCase.abandon(memberId, positiveNumber(orderId))));
	}

	/**
	 * 주문 번호와 이어 볼 위치를 문자열로 받아 직접 읽는다. 숫자 타입으로 받으면 숫자가 아닌 값이 변환 실패로 서버
	 * 오류가 되고, 0과 음수는 없는 주문으로 답하게 된다.
	 */
	private static Long positiveNumber(String value) {
		long parsed = number(value);
		if (parsed < 1) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
		return parsed;
	}

	private static int pageSize(String value) {
		long parsed = number(value);
		if (parsed < 1 || parsed > MAX_PAGE_SIZE) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
		return (int)parsed;
	}

	private static long number(String value) {
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException ex) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
	}

	/**
	 * 본문이 없거나 품목 목록이 비면 빈 목록으로 넘긴다 — 남은 수량 전부를 취소한다는 뜻이고, 그 해석은
	 * 주문이 한다. 같은 품목 두 줄과 1보다 작은 수량도 주문이 판정한다. 여기서 거르면 남의 주문에 실어 보낸
	 * 요청이 없는 주문보다 먼저 거부된다.
	 */
	private static List<OrderCancelLine> cancelLines(OrderCancelRequest request) {
		if (request == null || request.getItems() == null) {
			return List.of();
		}
		return request.getItems().stream()
			.map(item -> new OrderCancelLine(item.getOrderItemId(), item.getQuantity()))
			.toList();
	}
}
