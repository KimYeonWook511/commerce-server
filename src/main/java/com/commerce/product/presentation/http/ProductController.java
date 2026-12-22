package com.commerce.product.presentation.http;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.ApiResponse;
import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.application.dto.ProductDetailResult;
import com.commerce.product.application.dto.ProductPageResult;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.presentation.http.request.ProductListRequest;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/products")
public class ProductController {

	private final ProductService productService;

	@GetMapping
	public ResponseEntity<ApiResponse<ProductPageResult<ProductSummaryResult>>> getProducts(
		@RequestParam(required = false) String keyword,
		@RequestParam(required = false) String sort,
		@RequestParam(required = false) String page
	) {
		ProductPageResult<ProductSummaryResult> result =
			productService.getProducts(ProductListRequest.read(keyword, sort, page));

		return ResponseEntity.status(HttpStatus.OK)
			.body(ApiResponse.of(result));
	}

	@GetMapping("/{productId}")
	public ResponseEntity<ApiResponse<ProductDetailResult>> getProduct(@PathVariable Long productId) {
		if (productId == null || productId < 1) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		return ResponseEntity.status(HttpStatus.OK)
			.body(ApiResponse.of(productService.getProduct(productId)));
	}
}
