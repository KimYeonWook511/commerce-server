package com.commerce.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductDetailResult;
import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.application.dto.ProductPageResult;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

	@Mock
	private ProductRepository productRepository;

	@Mock
	private StockRepository stockRepository;

	@InjectMocks
	private ProductService productService;

	@DisplayName("구매자 목록은 판매 중·품절 상품의 한 페이지를 읽고 재고 수량으로 품절로 보이는지를 싣는다")
	@Test
	void getProducts_whenProductsExist_returnsPageWithSoldOut() {
		// given
		Product withStock = createProduct(2L, "with stock", 3000, ProductStatus.ON_SALE, LocalDateTime.of(2026, 4, 26, 12, 0));
		Product withoutStock = createProduct(1L, "without stock", 1000, ProductStatus.ON_SALE,
			LocalDateTime.of(2026, 4, 25, 12, 0));
		given(productRepository.count(ProductStatus.publicStatuses(), null)).willReturn(41L);
		given(productRepository.findPage(ProductStatus.publicStatuses(), null, ProductSort.PRICE_ASC, 20L, 20))
			.willReturn(List.of(withStock, withoutStock));
		given(stockRepository.findQuantitiesByProductIds(List.of(2L, 1L))).willReturn(Map.of(2L, 3, 1L, 0));

		// when
		ProductPageResult<ProductSummaryResult> result = productService.getProducts(query(null, ProductSort.PRICE_ASC, "2"));

		// then
		assertThat(result.getTotalCount()).isEqualTo(41);
		assertThat(result.getTotalPages()).isEqualTo(3);
		assertThat(result.getProducts()).extracting(ProductSummaryResult::getProductId).containsExactly(2L, 1L);
		assertThat(result.getProducts()).extracting(ProductSummaryResult::isSoldOut).containsExactly(false, true);
	}

	@DisplayName("관리자 목록은 세 판매 상태 모두를 조건으로 읽는다")
	@Test
	void getAdminProducts_whenCalled_readsAllStatuses() {
		// given
		List<ProductStatus> allStatuses = List.of(ProductStatus.values());
		Product stopped = createProduct(1L, "stopped", 1000, ProductStatus.STOPPED, LocalDateTime.of(2026, 4, 26, 12, 0));
		given(productRepository.count(allStatuses, null)).willReturn(1L);
		given(productRepository.findPage(allStatuses, null, ProductSort.LATEST, 0L, 20)).willReturn(List.of(stopped));
		given(stockRepository.findQuantitiesByProductIds(List.of(1L))).willReturn(Map.of(1L, 5));

		// when
		ProductPageResult<AdminProductResult> result = productService.getAdminProducts(query(null, ProductSort.LATEST, "1"));

		// then
		assertThat(result.getTotalCount()).isEqualTo(1);
		assertThat(result.getTotalPages()).isEqualTo(1);
		assertThat(result.getProducts()).singleElement().satisfies(product -> {
			assertThat(product.getStatus()).isEqualTo(ProductStatus.STOPPED);
			assertThat(product.isSoldOut()).isFalse();
		});
	}

	@DisplayName("검색어는 영문 대문자만 소문자로 바꿔 저장소에 넘긴다")
	@Test
	void getProducts_whenKeywordGiven_passesSearchForm() {
		// given
		given(productRepository.count(ProductStatus.publicStatuses(), "basic shirt Ω")).willReturn(0L);

		// when
		ProductPageResult<ProductSummaryResult> result =
			productService.getProducts(query("Basic SHIRT Ω", ProductSort.LATEST, "1"));

		// then
		assertThat(result.getTotalCount()).isZero();
		assertThat(result.getTotalPages()).isZero();
		assertThat(result.getProducts()).isEmpty();
		then(productRepository).should(never()).findPage(any(), any(), any(), anyLong(), anyInt());
	}

	@DisplayName("건너뛸 수가 상품 수 이상이면 64비트를 넘는 페이지 번호여도 상품을 읽지 않고 빈 목록과 전체 수를 준다")
	@Test
	void getProducts_whenPageBeyondTotal_returnsEmptyWithoutReading() {
		// given
		given(productRepository.count(ProductStatus.publicStatuses(), null)).willReturn(45L);

		// when
		ProductPageResult<ProductSummaryResult> result =
			productService.getProducts(query(null, ProductSort.LATEST, "99999999999999999999999999"));

		// then
		assertThat(result.getTotalCount()).isEqualTo(45);
		assertThat(result.getTotalPages()).isEqualTo(3);
		assertThat(result.getProducts()).isEmpty();
		then(productRepository).should(never()).findPage(any(), any(), any(), anyLong(), anyInt());
		then(stockRepository).shouldHaveNoInteractions();
	}

	@DisplayName("상품 수가 20의 배수면 페이지 수가 나머지 없이 나뉘고, 마지막 다음 페이지는 빈 목록이다")
	@Test
	void getProducts_whenTotalIsMultipleOfPageSize_returnsExactPages() {
		// given
		given(productRepository.count(ProductStatus.publicStatuses(), null)).willReturn(40L);

		// when
		ProductPageResult<ProductSummaryResult> result = productService.getProducts(query(null, ProductSort.LATEST, "3"));

		// then
		assertThat(result.getTotalPages()).isEqualTo(2);
		assertThat(result.getProducts()).isEmpty();
	}

	@DisplayName("상품 상세 조회는 재고 수량을 함께 반환한다")
	@Test
	void getProduct_whenStockExists_returnProductDetail() {
		// given
		Product product = createProduct(
			1L,
			"product",
			1000,
			ProductStatus.ON_SALE,
			LocalDateTime.of(2026, 4, 26, 12, 0)
		);
		Stock stock = createStock(product, 7);

		given(productRepository.findVisibleProduct(1L, ProductStatus.publicStatuses()))
			.willReturn(Optional.of(product));
		given(stockRepository.findByProductId(1L)).willReturn(Optional.of(stock));

		// when
		ProductDetailResult result = productService.getProduct(1L);

		// then
		assertThat(result.getProductId()).isEqualTo(1L);
		assertThat(result.getName()).isEqualTo("product");
		assertThat(result.getPrice()).isEqualTo(1000);
		assertThat(result.getStockQuantity()).isEqualTo(7);
	}

	@DisplayName("재고 레코드가 없으면 재고 수량은 0으로 반환한다")
	@Test
	void getProduct_whenStockMissing_returnZeroStockQuantity() {
		// given
		Product product = createProduct(
			1L,
			"product",
			1000,
			ProductStatus.SOLD_OUT,
			LocalDateTime.of(2026, 4, 26, 12, 0)
		);

		given(productRepository.findVisibleProduct(1L, ProductStatus.publicStatuses()))
			.willReturn(Optional.of(product));
		given(stockRepository.findByProductId(1L)).willReturn(Optional.empty());

		// when
		ProductDetailResult result = productService.getProduct(1L);

		// then
		assertThat(result.getStockQuantity()).isEqualTo(0);
	}

	@DisplayName("없는 상품 상세 조회는 상품 없음 예외를 던진다")
	@Test
	void getProduct_whenProductMissing_throwProductNotFound() {
		// given
		given(productRepository.findVisibleProduct(1L, ProductStatus.publicStatuses()))
			.willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> productService.getProduct(1L))
			.isInstanceOf(ProductException.class)
			.satisfies(exception -> {
				ProductException productException = (ProductException)exception;
				assertThat(productException.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND);
			});
	}

	@DisplayName("판매중지 상품 상세 조회는 상품 없음 예외를 던진다")
	@Test
	void getProduct_whenProductStopped_throwProductNotFound() {
		// given
		given(productRepository.findVisibleProduct(1L, ProductStatus.publicStatuses()))
			.willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> productService.getProduct(1L))
			.isInstanceOf(ProductException.class)
			.satisfies(exception -> {
				ProductException productException = (ProductException)exception;
				assertThat(productException.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND);
			});
	}

	@DisplayName("관리자 상세는 판매 중지 상품도 돌려주고 재고 수량으로 품절로 보이는지를 싣는다")
	@Test
	void getAdminProduct_whenStoppedProductWithStock_returnsResultWithSoldOut() {
		// given
		Product product = createProduct(1L, "product", 1000, ProductStatus.STOPPED, LocalDateTime.of(2026, 4, 26, 12, 0));
		given(productRepository.findNotDeletedProduct(1L)).willReturn(Optional.of(product));
		given(stockRepository.findQuantitiesByProductIds(List.of(1L))).willReturn(Map.of(1L, 3));

		// when
		AdminProductResult result = productService.getAdminProduct(1L);

		// then
		assertThat(result.getProductId()).isEqualTo(1L);
		assertThat(result.getStatus()).isEqualTo(ProductStatus.STOPPED);
		assertThat(result.isSoldOut()).isFalse();
	}

	@DisplayName("관리자 상세는 삭제했거나 없는 상품이면 상품 없음 예외를 던진다")
	@Test
	void getAdminProduct_whenProductMissing_throwProductNotFound() {
		// given
		given(productRepository.findNotDeletedProduct(1L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> productService.getAdminProduct(1L))
			.isInstanceOf(ProductException.class)
			.satisfies(exception -> assertThat(((ProductException)exception).getErrorCode())
				.isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND));
	}

	@DisplayName("등록은 상품을 저장하고 재고가 없으면 품절로 보인다고 답한다")
	@Test
	void createProduct_whenNoStock_savesAndReturnsSoldOut() {
		// given
		given(productRepository.save(any(Product.class))).willAnswer(invocation -> {
			Product saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 1L);
			return saved;
		});
		given(stockRepository.findQuantitiesByProductIds(List.of(1L))).willReturn(Map.of(1L, 0));

		// when
		AdminProductResult result = productService.createProduct(writeCommand("product", 10000, ProductStatus.ON_SALE));

		// then
		assertThat(result.getProductId()).isEqualTo(1L);
		assertThat(result.getName()).isEqualTo("product");
		assertThat(result.getPrice()).isEqualTo(10000);
		assertThat(result.getStatus()).isEqualTo(ProductStatus.ON_SALE);
		assertThat(result.isSoldOut()).isTrue();
	}

	@DisplayName("수정은 상품을 잠가 읽고 보낸 값으로 모두 바꾼다")
	@Test
	void updateProduct_whenNotDeletedProductExists_readsWithLockAndUpdates() {
		// given
		Product product = Product.create("product", 1000, "description", "https://example.com/a.png", ProductStatus.ON_SALE);
		ReflectionTestUtils.setField(product, "id", 1L);
		given(productRepository.findNotDeletedByIdForUpdate(1L)).willReturn(Optional.of(product));
		given(stockRepository.findQuantitiesByProductIds(List.of(1L))).willReturn(Map.of(1L, 5));

		// when
		AdminProductResult result = productService.updateProduct(1L, writeCommand("updated", 12000, ProductStatus.SOLD_OUT));

		// then
		assertThat(result.getName()).isEqualTo("updated");
		assertThat(result.getPrice()).isEqualTo(12000);
		assertThat(result.getDescription()).isNull();
		assertThat(result.getImageUrl()).isNull();
		assertThat(result.getStatus()).isEqualTo(ProductStatus.SOLD_OUT);
		assertThat(result.isSoldOut()).isTrue();
		then(productRepository).should(never()).findNotDeletedProduct(any());
	}

	@DisplayName("수정은 삭제했거나 없는 상품이면 상품 없음 예외를 던진다")
	@Test
	void updateProduct_whenProductMissing_throwProductNotFound() {
		// given
		given(productRepository.findNotDeletedByIdForUpdate(1L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> productService.updateProduct(1L, writeCommand("updated", 12000, ProductStatus.ON_SALE)))
			.isInstanceOf(ProductException.class)
			.satisfies(exception -> assertThat(((ProductException)exception).getErrorCode())
				.isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND));
	}

	@DisplayName("삭제는 상품을 잠가 읽고 삭제한 때를 남긴다")
	@Test
	void deleteProduct_whenNotDeletedProductExists_readsWithLockAndSoftDeletes() {
		// given
		Product product = createProduct(1L, "product", 1000, ProductStatus.ON_SALE, LocalDateTime.of(2026, 4, 26, 12, 0));
		given(productRepository.findNotDeletedByIdForUpdate(1L)).willReturn(Optional.of(product));

		// when
		productService.deleteProduct(1L);

		// then
		assertThat(product.getDeletedAt()).isNotNull();
	}

	@DisplayName("삭제는 삭제했거나 없는 상품이면 상품 없음 예외를 던진다")
	@Test
	void deleteProduct_whenProductMissing_throwProductNotFound() {
		// given
		given(productRepository.findNotDeletedByIdForUpdate(1L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> productService.deleteProduct(1L))
			.isInstanceOf(ProductException.class)
			.satisfies(exception -> assertThat(((ProductException)exception).getErrorCode())
				.isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND));
	}

	private ProductWriteCommand writeCommand(String name, int price, ProductStatus status) {
		return ProductWriteCommand.builder()
			.name(name)
			.price(price)
			.status(status)
			.build();
	}

	private static ProductListQuery query(String keyword, ProductSort sort, String page) {
		return ProductListQuery.builder().keyword(keyword).sort(sort).page(new BigInteger(page)).build();
	}

	private Product createProduct(Long id, String name, int price, ProductStatus status, LocalDateTime createdAt) {
		Product product = Product.create(name, price, null, null, status);
		ReflectionTestUtils.setField(product, "id", id);
		ReflectionTestUtils.setField(product, "createdAt", createdAt);
		return product;
	}

	private Stock createStock(Product product, int quantity) {
		return Stock.create(product.getId(), quantity);
	}
}
