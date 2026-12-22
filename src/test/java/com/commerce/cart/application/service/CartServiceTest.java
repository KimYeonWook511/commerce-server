package com.commerce.cart.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long PRODUCT_ID = 10L;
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

	// ── 담기 ──

	@DisplayName("넣는 수량이 범위 밖이면 아무것도 읽거나 쓰지 않고 CART_QUANTITY_OUT_OF_RANGE로 거부한다")
	@ParameterizedTest
	@ValueSource(ints = {0, 100})
	void add_whenQuantityOutOfRange_rejectsWithoutTouchingDb(int quantity) {
		assertRejected(() -> cartService.add(command(quantity)), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);

		then(cartItemRepository).shouldHaveNoInteractions();
		then(productRepository).shouldHaveNoInteractions();
		then(stockRepository).shouldHaveNoInteractions();
	}

	@DisplayName("없거나 판매 중지되거나 삭제된 상품은 CART_PRODUCT_NOT_FOR_SALE로 거부하고 재고와 장바구니를 보지 않는다")
	@Test
	void add_whenProductNotVisible_rejectsAsNotForSale() {
		Product deleted = product(PRODUCT_ID, 1000, ProductStatus.ON_SALE);
		deleted.softDelete();
		given(productRepository.findById(PRODUCT_ID)).willReturn(
			Optional.empty(), Optional.of(product(PRODUCT_ID, 1000, ProductStatus.STOPPED)), Optional.of(deleted));

		for (int i = 0; i < 3; i++) {
			assertRejected(() -> cartService.add(command(1)), CartErrorCode.CART_PRODUCT_NOT_FOR_SALE);
		}
		then(stockRepository).shouldHaveNoInteractions();
		then(cartItemRepository).shouldHaveNoInteractions();
	}

	@DisplayName("판매 상태가 품절이거나 재고가 0이거나 재고 행이 없으면 CART_PRODUCT_SOLD_OUT으로 거부한다")
	@Test
	void add_whenProductShownSoldOut_rejectsAsSoldOut() {
		given(productRepository.findById(PRODUCT_ID)).willReturn(
			Optional.of(product(PRODUCT_ID, 1000, ProductStatus.SOLD_OUT)),
			Optional.of(product(PRODUCT_ID, 1000, ProductStatus.ON_SALE)));
		given(stockRepository.findQuantityByProductId(PRODUCT_ID))
			.willReturn(Optional.of(10), Optional.of(0), Optional.empty());

		for (int i = 0; i < 3; i++) {
			assertRejected(() -> cartService.add(command(1)), CartErrorCode.CART_PRODUCT_SOLD_OUT);
		}
		then(cartItemRepository).shouldHaveNoInteractions();
	}

	@DisplayName("장바구니에 없는 상품은 수량을 더해 보지 않고 바로 넣는다")
	@Test
	void add_whenNotInCart_insertsWithoutUpdating() {
		givenPurchasable();
		given(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID)).willReturn(Optional.empty());
		given(cartItemRepository.insertIfNotFull(any())).willReturn(true);

		assertThat(cartService.add(command(3))).isEqualTo(3);

		then(cartItemRepository).should().insertIfNotFull(argThat(item -> item.getMemberId().equals(MEMBER_ID)
			&& item.getProductId().equals(PRODUCT_ID) && item.getQuantity() == 3));
		then(cartItemRepository).should(never()).addQuantity(any(), any(), anyInt());
	}

	@DisplayName("장바구니가 가득 차 넣지 못하면 CART_FULL로 거부한다")
	@Test
	void add_whenCartFull_rejects() {
		givenPurchasable();
		given(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID)).willReturn(Optional.empty());
		given(cartItemRepository.insertIfNotFull(any())).willReturn(false);

		assertRejected(() -> cartService.add(command(3)), CartErrorCode.CART_FULL);
	}

	@DisplayName("이미 있는 상품은 수량을 더하고, 더한 뒤 다시 읽은 수량으로 답한다")
	@Test
	void add_whenInCart_addsAndReturnsReloadedQuantity() {
		givenPurchasable();
		given(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID)).willReturn(
			Optional.of(CartItem.create(MEMBER_ID, PRODUCT_ID, 2)),
			Optional.of(CartItem.create(MEMBER_ID, PRODUCT_ID, 9)));
		given(cartItemRepository.addQuantity(MEMBER_ID, PRODUCT_ID, 3)).willReturn(true);

		assertThat(cartService.add(command(3))).isEqualTo(9);

		then(cartItemRepository).should(never()).insertIfNotFull(any());
	}

	@DisplayName("더한 수량이 99를 넘으면 CART_QUANTITY_OUT_OF_RANGE로 거부하고 쓰지 않는다")
	@Test
	void add_whenSumExceedsMax_rejectsWithoutWriting() {
		givenPurchasable();
		given(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID))
			.willReturn(Optional.of(CartItem.create(MEMBER_ID, PRODUCT_ID, 98)));

		assertRejected(() -> cartService.add(command(2)), CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);

		then(cartItemRepository).should(never()).addQuantity(any(), any(), anyInt());
	}

	@DisplayName("있던 상품의 수량이 더해지지 않으면 읽은 뒤 다른 요청이 바꾼 것이라 겹쳐서 졌다고 알린다")
	@Test
	void add_whenItemChangedAfterRead_throwsChangedConcurrently() {
		givenPurchasable();
		given(cartItemRepository.findByMemberIdAndProductId(MEMBER_ID, PRODUCT_ID))
			.willReturn(Optional.of(CartItem.create(MEMBER_ID, PRODUCT_ID, 2)));
		given(cartItemRepository.addQuantity(MEMBER_ID, PRODUCT_ID, 3)).willReturn(false);

		assertThatThrownBy(() -> cartService.add(command(3))).isInstanceOf(CartChangedConcurrentlyException.class);
	}

	// ── 수량 변경과 삭제 ──

	@DisplayName("바꿀 수량이 범위 밖이면 DB를 바꾸지 않고 CART_QUANTITY_OUT_OF_RANGE로 거부한다")
	@ParameterizedTest
	@ValueSource(ints = {0, 100})
	void changeQuantity_whenOutOfRange_rejectsWithoutTouchingDb(int quantity) {
		assertRejected(() -> cartService.changeQuantity(MEMBER_ID, PRODUCT_ID, quantity),
			CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);

		then(cartItemRepository).shouldHaveNoInteractions();
	}

	@DisplayName("장바구니에 없는 상품의 수량을 바꾸면 CART_ITEM_NOT_FOUND로 거부한다")
	@Test
	void changeQuantity_whenNotInCart_rejects() {
		given(cartItemRepository.changeQuantity(MEMBER_ID, PRODUCT_ID, 5)).willReturn(false);

		assertRejected(() -> cartService.changeQuantity(MEMBER_ID, PRODUCT_ID, 5), CartErrorCode.CART_ITEM_NOT_FOUND);
	}

	@DisplayName("지울 상품 번호가 없으면 DB에 문장을 보내지 않는다")
	@Test
	void remove_whenNoProductIds_sendsNothing() {
		cartService.remove(MEMBER_ID, List.of());

		then(cartItemRepository).shouldHaveNoInteractions();
	}

	// ── 헬퍼 ──

	private static void assertRejected(ThrowingCallable call, CartErrorCode expected) {
		assertThatThrownBy(call).isInstanceOfSatisfying(CartException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	private static CartItemAddCommand command(int quantity) {
		return CartItemAddCommand.builder().memberId(MEMBER_ID).productId(PRODUCT_ID).quantity(quantity).build();
	}

	private void givenPurchasable() {
		given(productRepository.findById(PRODUCT_ID))
			.willReturn(Optional.of(product(PRODUCT_ID, 1000, ProductStatus.ON_SALE)));
		given(stockRepository.findQuantityByProductId(PRODUCT_ID)).willReturn(Optional.of(1));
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
