package com.commerce.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class CreateProductServiceTest {

	@Mock
	private ProductRepository productRepository;

	@Mock
	private StockRepository stockRepository;

	@InjectMocks
	private CreateProductService createProductService;

	@DisplayName("등록은 상품과 수량 0인 재고를 저장하고 품절로 보인다고 답한다")
	@Test
	void createProduct_whenCalled_savesProductAndZeroStock() {
		// given
		given(productRepository.save(any(Product.class))).willAnswer(invocation -> {
			Product saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 1L);
			return saved;
		});
		given(stockRepository.save(any(Stock.class))).willAnswer(invocation -> invocation.getArgument(0));

		// when
		AdminProductResult result = createProductService.createProduct(ProductWriteCommand.builder()
			.name("product")
			.price(10000)
			.status(ProductStatus.ON_SALE)
			.build());

		// then
		ArgumentCaptor<Stock> stockCaptor = ArgumentCaptor.forClass(Stock.class);
		then(stockRepository).should().save(stockCaptor.capture());
		assertThat(stockCaptor.getValue().getProductId()).isEqualTo(1L);
		assertThat(stockCaptor.getValue().getQuantity()).isZero();
		assertThat(result.getProductId()).isEqualTo(1L);
		assertThat(result.getName()).isEqualTo("product");
		assertThat(result.getPrice()).isEqualTo(10000);
		assertThat(result.getStatus()).isEqualTo(ProductStatus.ON_SALE);
		assertThat(result.isSoldOut()).isTrue();
	}
}
