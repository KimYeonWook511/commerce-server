package com.commerce.cart.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class CartService {

	private final CartItemRepository cartItemRepository;
	private final ProductRepository productRepository;
	private final StockRepository stockRepository;

	/** 반복 읽기 트랜잭션이라 한 응답의 장바구니 상품·상품·재고가 같은 때의 것이다 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public CartResult getMyCart(Long memberId) {
		List<CartItem> cartItems = cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(memberId);
		if (cartItems.isEmpty()) {
			return new CartResult(List.of());
		}

		List<Long> productIds = cartItems.stream()
			.map(CartItem::getProductId)
			.toList();
		Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));
		Map<Long, Integer> stockQuantities = stockRepository.findQuantitiesByProductIds(productIds);

		List<CartItemResult> items = new ArrayList<>();
		for (CartItem cartItem : cartItems) {
			Product product = productsById.get(cartItem.getProductId());
			if (product == null) {
				log.warn("장바구니 상품 누락 memberId={} productId={}", memberId, cartItem.getProductId());
				continue;
			}
			items.add(toItemResult(cartItem, product, stockQuantities.getOrDefault(product.getId(), 0)));
		}
		return new CartResult(items);
	}

	private CartItemResult toItemResult(CartItem cartItem, Product product, int stockQuantity) {
		int quantity = cartItem.getQuantity();
		CartItemAvailability availability = CartItemAvailability.of(
			!product.isPubliclyVisible(), product.isShownSoldOut(stockQuantity), stockQuantity, quantity
		);
		CartItemResult.CartItemResultBuilder result = CartItemResult.builder()
			.productId(product.getId())
			.name(product.getName())
			.quantity(quantity)
			.availability(availability);

		if (availability != CartItemAvailability.DISCONTINUED) {
			result.price(product.getPrice())
				.imageUrl(product.getImageUrl())
				.lineAmount((long)product.getPrice() * quantity);
		}
		if (availability == CartItemAvailability.INSUFFICIENT_STOCK) {
			result.stockQuantity(stockQuantity);
		}
		return result.build();
	}
}
