package com.commerce.cart.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

	private static final Long MEMBER_ID = 1L;
	private static final String IMAGE_URL = "https://example.com/product.png";

	@Mock
	private CartItemRepository cartItemRepository;

	@Mock
	private ProductRepository productRepository;

	@Mock
	private StockRepository stockRepository;

	@InjectMocks
	private CartService cartService;

	@DisplayName("비어 있는 장바구니는 빈 목록과 0을 주고 상품과 재고를 읽지 않는다")
	@Test
	void getMyCart_whenEmpty_returnsEmptyWithoutReadingProducts() {
		// given
		given(cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(MEMBER_ID)).willReturn(List.of());

		// when
		CartResult result = cartService.getMyCart(MEMBER_ID);

		// then
		assertThat(result.getItems()).isEmpty();
		assertThat(result.getItemCount()).isZero();
		then(productRepository).shouldHaveNoInteractions();
		then(stockRepository).shouldHaveNoInteractions();
	}

	@DisplayName("상품과 재고를 한 번씩 읽어 장바구니 순서대로 지금 가격, 줄 금액, 살 수 있는지를 싣는다")
	@Test
	void getMyCart_whenItemsExist_returnsItemsInCartOrder() {
		// given
		givenCart(CartItem.create(MEMBER_ID, 20L, 5), CartItem.create(MEMBER_ID, 10L, 2));
		given(productRepository.findAllById(List.of(20L, 10L))).willReturn(List.of(
			product(10L, 1000, ProductStatus.ON_SALE), product(20L, 500, ProductStatus.ON_SALE)));
		given(stockRepository.findQuantitiesByProductIds(List.of(20L, 10L))).willReturn(Map.of(10L, 2, 20L, 3));

		// when
		CartResult result = cartService.getMyCart(MEMBER_ID);

		// then
		assertThat(result.getItemCount()).isEqualTo(2);
		assertThat(result.getItems()).usingRecursiveFieldByFieldElementComparator().containsExactly(
			CartItemResult.builder()
				.productId(20L).name("product-20").imageUrl(IMAGE_URL).price(500).quantity(5).lineAmount(2500L)
				.availability(CartItemAvailability.INSUFFICIENT_STOCK).stockQuantity(3)
				.build(),
			CartItemResult.builder()
				.productId(10L).name("product-10").imageUrl(IMAGE_URL).price(1000).quantity(2).lineAmount(2000L)
				.availability(CartItemAvailability.AVAILABLE)
				.build()
		);
	}

	@DisplayName("판매 종료면 가격·대표 사진 주소·줄 금액·재고 수량을 싣지 않는다")
	@Test
	void getMyCart_whenDiscontinued_omitsPriceImageAndAmount() {
		// given
		givenCart(CartItem.create(MEMBER_ID, 10L, 2));
		given(productRepository.findAllById(List.of(10L))).willReturn(List.of(product(10L, 1000, ProductStatus.STOPPED)));
		given(stockRepository.findQuantitiesByProductIds(List.of(10L))).willReturn(Map.of(10L, 1));

		// when
		CartResult result = cartService.getMyCart(MEMBER_ID);

		// then
		assertThat(result.getItems()).usingRecursiveFieldByFieldElementComparator().containsExactly(
			CartItemResult.builder()
				.productId(10L).name("product-10").quantity(2).availability(CartItemAvailability.DISCONTINUED)
				.build()
		);
	}

	private void givenCart(CartItem... cartItems) {
		given(cartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(MEMBER_ID)).willReturn(List.of(cartItems));
	}

	private Product product(Long id, int price, ProductStatus status) {
		Product product = Product.create("product-" + id, price, null, IMAGE_URL, status);
		ReflectionTestUtils.setField(product, "id", id);
		return product;
	}
}
