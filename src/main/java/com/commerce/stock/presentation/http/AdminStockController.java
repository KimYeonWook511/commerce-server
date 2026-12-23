package com.commerce.stock.presentation.http;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.ApiResponse;
import com.commerce.common.security.Role;
import com.commerce.common.security.annotation.AuthenticatedMemberId;
import com.commerce.common.security.annotation.RequireRole;
import com.commerce.product.presentation.http.request.ProductIdPath;
import com.commerce.stock.application.dto.StockChangeResult;
import com.commerce.stock.application.dto.StockHistoryPageResult;
import com.commerce.stock.application.dto.StockResult;
import com.commerce.stock.application.service.AdminStockService;
import com.commerce.stock.application.usecase.ChangeStockUseCase;
import com.commerce.stock.presentation.http.request.StockChangeRequest;
import com.commerce.stock.presentation.http.request.StockHistoryPageRequest;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/products/{productId}/stock")
public class AdminStockController {

	private final AdminStockService adminStockService;
	private final ChangeStockUseCase changeStockUseCase;

	@GetMapping
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<StockResult>> getStock(@PathVariable String productId) {
		return ResponseEntity.ok(ApiResponse.of(adminStockService.getStock(ProductIdPath.read(productId))));
	}

	// 재고 멱등 키가 없을 때도 어느 값이 틀렸는지 담아 답하려고 required=false로 받아 요청을 읽는 쪽이 검사한다.
	@PostMapping("/increase")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<StockChangeResult>> increaseStock(
		@PathVariable String productId,
		@AuthenticatedMemberId Long operatorMemberId,
		@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
		@RequestBody JsonNode body
	) {
		StockChangeResult result = changeStockUseCase.change(
			StockChangeRequest.readIncrease(productId, operatorMemberId, idempotencyKey, body));

		return ResponseEntity.ok(ApiResponse.of(result));
	}

	@PostMapping("/decrease")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<StockChangeResult>> decreaseStock(
		@PathVariable String productId,
		@AuthenticatedMemberId Long operatorMemberId,
		@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
		@RequestBody JsonNode body
	) {
		StockChangeResult result = changeStockUseCase.change(
			StockChangeRequest.readDecrease(productId, operatorMemberId, idempotencyKey, body));

		return ResponseEntity.ok(ApiResponse.of(result));
	}

	@GetMapping("/histories")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<StockHistoryPageResult>> getStockHistories(
		@PathVariable String productId,
		@RequestParam(required = false) String page
	) {
		StockHistoryPageResult result = adminStockService.getHistories(
			ProductIdPath.read(productId), StockHistoryPageRequest.readOrNull(page));

		return ResponseEntity.ok(ApiResponse.of(result));
	}
}
