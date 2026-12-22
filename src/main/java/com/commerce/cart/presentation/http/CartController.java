package com.commerce.cart.presentation.http;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.cart.application.dto.CartItemCountResult;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.presentation.http.request.CartItemAddRequest;
import com.commerce.cart.presentation.http.request.CartItemRemoveRequest;
import com.commerce.cart.presentation.http.request.CartItemUpdateRequest;
import com.commerce.common.ApiResponse;
import com.commerce.common.security.annotation.AuthenticatedMemberId;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/cart")
public class CartController {

	private final AddCartItemUseCase addCartItemUseCase;
	private final CartService cartService;
	private final UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;
	private final RemoveCartItemsUseCase removeCartItemsUseCase;

	@PostMapping("/items")
	public ResponseEntity<ApiResponse<CartItemSummaryResult>> addCartItem(
		@AuthenticatedMemberId Long memberId,
		@RequestBody JsonNode body
	) {
		CartItemSummaryResult result = addCartItemUseCase.add(CartItemAddRequest.read(memberId, body));
		return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.of(result));
	}

	@GetMapping
	public ResponseEntity<ApiResponse<CartResult>> getMyCart(
		@AuthenticatedMemberId Long memberId
	) {
		CartResult result = cartService.getMyCart(memberId);
		return ResponseEntity.status(HttpStatus.OK).body(ApiResponse.of(result));
	}

	@PatchMapping("/items/{productId}")
	public ResponseEntity<ApiResponse<CartItemSummaryResult>> updateCartItemQuantity(
		@AuthenticatedMemberId Long memberId,
		@PathVariable String productId,
		@RequestBody JsonNode body
	) {
		CartItemUpdateRequest request = CartItemUpdateRequest.read(productId, body);
		CartItemSummaryResult result =
			updateCartItemQuantityUseCase.update(memberId, request.productId(), request.quantity());
		return ResponseEntity.status(HttpStatus.OK).body(ApiResponse.of(result));
	}

	@DeleteMapping("/items")
	public ResponseEntity<ApiResponse<CartItemCountResult>> removeCartItems(
		@AuthenticatedMemberId Long memberId,
		@RequestParam(required = false) String productIds
	) {
		CartItemCountResult result = removeCartItemsUseCase.remove(memberId, CartItemRemoveRequest.read(productIds));
		return ResponseEntity.status(HttpStatus.OK).body(ApiResponse.of(result));
	}
}
