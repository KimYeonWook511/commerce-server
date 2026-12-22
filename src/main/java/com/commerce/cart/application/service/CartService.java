package com.commerce.cart.application.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.CartRules;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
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

	/**
	 * 상품 20개 상한은 새 상품을 넣는 문장이 센 범위를 커밋까지 잠그는 데 기대므로 반복 읽기 트랜잭션이어야 한다.
	 * 그 상품이 있는지 먼저 읽고 수량 더하기와 새로 넣기 가운데 하나만 한다. 없는 상품의 수량을 더해 보면 빈 구간을
	 * 잠가 겹친 담기의 데드락이 는다.
	 *
	 * @return 담은 뒤 그 상품의 장바구니 수량
	 */
	@Transactional(isolation = Isolation.REPEATABLE_READ)
	public int add(CartItemAddCommand command) {
		Long memberId = command.getMemberId();
		Long productId = command.getProductId();
		validateQuantity(command.getQuantity());
		validatePurchasable(productId);

		int quantity = cartItemRepository.findByMemberIdAndProductId(memberId, productId)
			.map(cartItem -> addToExisting(cartItem, command.getQuantity()))
			.orElseGet(() -> addNew(CartItem.create(memberId, productId, command.getQuantity())));

		log.info("장바구니 담기 memberId={} productId={} quantity={}", memberId, productId, quantity);
		return quantity;
	}

	@Transactional
	public void changeQuantity(Long memberId, Long productId, int quantity) {
		validateQuantity(quantity);
		if (!cartItemRepository.changeQuantity(memberId, productId, quantity)) {
			throw new CartException(CartErrorCode.CART_ITEM_NOT_FOUND);
		}
		log.info("장바구니 수량 변경 memberId={} productId={} quantity={}", memberId, productId, quantity);
	}

	/** 장바구니에 없는 상품 번호는 지운 것과 같다 */
	@Transactional
	public void remove(Long memberId, Collection<Long> productIds) {
		if (productIds.isEmpty()) {
			return;
		}
		cartItemRepository.deleteAll(memberId, productIds);
		log.info("장바구니 삭제 memberId={} productIds={}", memberId, productIds);
	}

	/** 쓰기를 커밋한 뒤 따로 부른다. 쓰기 트랜잭션 안에서 세면 먼저 처리된 겹친 요청의 결과가 빠진다 */
	@Transactional(readOnly = true)
	public int countItems(Long memberId) {
		return cartItemRepository.countByMemberId(memberId);
	}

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

	private void validateQuantity(int quantity) {
		if (!CartRules.isValidQuantity(quantity)) {
			throw new CartException(CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		}
	}

	private void validatePurchasable(Long productId) {
		Product product = productRepository.findById(productId)
			.filter(Product::isPubliclyVisible)
			.orElseThrow(() -> new CartException(CartErrorCode.CART_PRODUCT_NOT_FOR_SALE));
		int stockQuantity = stockRepository.findQuantityByProductId(productId).orElse(0);
		if (product.isShownSoldOut(stockQuantity)) {
			throw new CartException(CartErrorCode.CART_PRODUCT_SOLD_OUT);
		}
	}

	/** 읽은 뒤 다른 요청이 수량을 바꿨을 수 있어, 답할 수량은 더한 뒤 같은 트랜잭션에서 다시 읽는다 */
	private int addToExisting(CartItem cartItem, int delta) {
		Long memberId = cartItem.getMemberId();
		Long productId = cartItem.getProductId();
		cartItem.quantityAfterAdding(delta);
		if (!cartItemRepository.addQuantity(memberId, productId, delta)) {
			throw new CartChangedConcurrentlyException();
		}
		return cartItemRepository.findByMemberIdAndProductId(memberId, productId).orElseThrow().getQuantity();
	}

	private int addNew(CartItem cartItem) {
		if (!cartItemRepository.insertIfNotFull(cartItem)) {
			throw new CartException(CartErrorCode.CART_FULL);
		}
		return cartItem.getQuantity();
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
