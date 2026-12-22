package com.commerce.product.presentation.http;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.ApiResponse;
import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.common.security.Role;
import com.commerce.common.security.annotation.RequireRole;
import com.commerce.product.application.dto.AdminProductDeleteResult;
import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.presentation.http.request.ProductIdPath;
import com.commerce.product.presentation.http.request.ProductWriteRequest;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/products")
public class AdminProductController {

	private final ProductService productService;

	@GetMapping("/{productId}")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<AdminProductResult>> getProduct(@PathVariable String productId) {
		AdminProductResult result = productService.getAdminProduct(ProductIdPath.read(productId));

		return ResponseEntity.status(HttpStatus.OK)
			.body(ApiResponse.of(result));
	}

	@PostMapping
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<AdminProductResult>> createProduct(@RequestBody JsonNode body) {
		AdminProductResult result = productService.createProduct(ProductWriteRequest.read(body));

		return ResponseEntity.status(HttpStatus.CREATED)
			.body(ApiResponse.of(result));
	}

	/** 입력 제약을 상품이 있는지보다 먼저 보므로 본문을 경로의 상품 번호보다 먼저 읽는다 */
	@PutMapping("/{productId}")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<AdminProductResult>> updateProduct(
		@PathVariable String productId,
		@RequestBody JsonNode body
	) {
		ProductWriteCommand command = ProductWriteRequest.read(body);
		AdminProductResult result = productService.updateProduct(ProductIdPath.read(productId), command);

		return ResponseEntity.status(HttpStatus.OK)
			.body(ApiResponse.of(result));
	}

	@DeleteMapping("/{productId}")
	@RequireRole(Role.ROLE_ADMIN)
	public ResponseEntity<ApiResponse<AdminProductDeleteResult>> deleteProduct(@PathVariable Long productId) {
		validateProductId(productId);

		AdminProductDeleteResult result = productService.deleteProduct(productId);

		return ResponseEntity.status(HttpStatus.OK)
			.body(ApiResponse.of(result));
	}

	private void validateProductId(Long productId) {
		if (productId == null || productId < 1) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
	}
}
