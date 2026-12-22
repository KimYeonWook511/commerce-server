package com.commerce.product.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ProductTest {

	@DisplayName("판매중 또는 품절 상품은 공개 조회 대상이다")
	@Test
	void isPubliclyVisible_whenStatusIsPublic_returnTrue() {
		// given
		Product onSaleProduct = createProduct(ProductStatus.ON_SALE);
		Product soldOutProduct = createProduct(ProductStatus.SOLD_OUT);

		// when & then
		assertThat(onSaleProduct.isPubliclyVisible()).isTrue();
		assertThat(soldOutProduct.isPubliclyVisible()).isTrue();
	}

	@DisplayName("판매중지 상품은 공개 조회 대상이 아니다")
	@Test
	void isPubliclyVisible_whenStatusIsStopped_returnFalse() {
		// given
		Product product = createProduct(ProductStatus.STOPPED);

		// when & then
		assertThat(product.isPubliclyVisible()).isFalse();
	}

	@DisplayName("soft delete 된 상품은 공개 조회 대상이 아니다")
	@Test
	void isPubliclyVisible_whenProductSoftDeleted_returnFalse() {
		// given
		Product product = createProduct(ProductStatus.ON_SALE);

		// when
		product.softDelete();

		// then
		assertThat(product.getDeletedAt()).isNotNull();
		assertThat(product.isPubliclyVisible()).isFalse();
	}

	@DisplayName("판매 중이거나 품절인 상품은 살 수 있는 상품이고, 품절만 품절이다")
	@Test
	void isOrderable_whenOnSaleOrSoldOut_returnTrue() {
		Product onSale = createProduct(ProductStatus.ON_SALE);
		Product soldOut = createProduct(ProductStatus.SOLD_OUT);

		assertThat(onSale.isOrderable()).isTrue();
		assertThat(onSale.isSoldOut()).isFalse();
		assertThat(soldOut.isOrderable()).isTrue();
		assertThat(soldOut.isSoldOut()).isTrue();
	}

	@DisplayName("판매 중지이거나 삭제된 상품은 살 수 없는 상품이다")
	@Test
	void isOrderable_whenStoppedOrDeleted_returnFalse() {
		Product stopped = createProduct(ProductStatus.STOPPED);
		Product deleted = createProduct(ProductStatus.ON_SALE);
		deleted.softDelete();

		assertThat(stopped.isOrderable()).isFalse();
		assertThat(deleted.isOrderable()).isFalse();
	}

	@DisplayName("상품 생성 시 상태는 필수다")
	@Test
	void createProduct_whenStatusIsNull_throwIllegalArgumentException() {
		// when & then
		assertThatThrownBy(() -> Product.create("product", 1000, null, null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessage("Product status is required.");
	}

	@DisplayName("상품 수정 시 필드를 갱신한다")
	@Test
	void update_whenValidValues_updateProduct() {
		// given
		Product product = createProduct(ProductStatus.ON_SALE);

		// when
		product.update(
			"updated-product",
			12000,
			"updated description",
			"https://example.com/updated.png",
			ProductStatus.SOLD_OUT
		);

		// then
		assertThat(product.getName()).isEqualTo("updated-product");
		assertThat(product.getPrice()).isEqualTo(12000);
		assertThat(product.getDescription()).isEqualTo("updated description");
		assertThat(product.getImageUrl()).isEqualTo("https://example.com/updated.png");
		assertThat(product.getStatus()).isEqualTo(ProductStatus.SOLD_OUT);
		assertThat(product.getSearchName()).isEqualTo("updated-product");
	}

	@DisplayName("가격이 1보다 작거나 10,000,000보다 크면 만들 수 없고, 두 경계값은 받는다")
	@Test
	void createProduct_whenPriceOutOfRange_throwIllegalArgumentException() {
		assertThatThrownBy(() -> Product.create("product", 0, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("product", 10_000_001, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);

		assertThat(Product.create("product", 1, null, null, ProductStatus.ON_SALE).getPrice()).isEqualTo(1);
		assertThat(Product.create("product", 10_000_000, null, null, ProductStatus.ON_SALE).getPrice())
			.isEqualTo(10_000_000);
	}

	@DisplayName("이름과 대표 사진 주소는 앞뒤 공백을 떼어 담고, 설명은 다듬지 않는다")
	@Test
	void createProduct_trimsNameAndImageUrlButNotDescription() {
		Product product = Product.create(
			"  셔츠 A  ", 1000, "  설명  ", "  https://example.com/a.png  ", ProductStatus.ON_SALE);

		assertThat(product.getName()).isEqualTo("셔츠 A");
		assertThat(product.getImageUrl()).isEqualTo("https://example.com/a.png");
		assertThat(product.getDescription()).isEqualTo("  설명  ");
	}

	@DisplayName("떼고 50자인 이름은 받고, 떼고 51자이거나 비는 이름은 거절한다")
	@Test
	void createProduct_checksTrimmedNameLength() {
		Product product = Product.create(" " + "a".repeat(50) + " ", 1000, null, null, ProductStatus.ON_SALE);
		assertThat(product.getName()).hasSize(50);

		assertThatThrownBy(() -> Product.create("a".repeat(51), 1000, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("   ", 1000, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create(null, 1000, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("설명은 null이거나 2,000자 이하여야 하고, 빈 문자열이나 공백뿐인 값은 거절한다")
	@Test
	void createProduct_checksDescription() {
		assertThat(Product.create("p", 1000, null, null, ProductStatus.ON_SALE).getDescription()).isNull();
		assertThat(Product.create("p", 1000, "a".repeat(2_000), null, ProductStatus.ON_SALE).getDescription())
			.hasSize(2_000);

		assertThatThrownBy(() -> Product.create("p", 1000, "a".repeat(2_001), null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("p", 1000, "", null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("p", 1000, "   ", null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("대표 사진 주소는 null이거나 다듬은 값이 https://로 시작하는 500자 이하여야 한다")
	@Test
	void createProduct_checksImageUrl() {
		String maxUrl = "https://" + "a".repeat(492);
		assertThat(Product.create("p", 1000, null, " " + maxUrl + " ", ProductStatus.ON_SALE).getImageUrl())
			.isEqualTo(maxUrl);

		assertThatThrownBy(() -> Product.create("p", 1000, null, maxUrl + "a", ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("p", 1000, null, "http://example.com", ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("p", 1000, null, "HTTPS://example.com", ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Product.create("p", 1000, null, "   ", ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("검색용 이름은 다듬은 이름에서 영문 대문자만 소문자로 바꾼 값이고 수정하면 함께 바뀐다")
	@Test
	void searchName_followsName() {
		Product product = Product.create("  ΩMEGA Shirt  ", 1000, null, null, ProductStatus.ON_SALE);
		assertThat(product.getSearchName()).isEqualTo("Ωmega shirt");

		product.update(" CAFÉ ", 1000, null, null, ProductStatus.ON_SALE);
		assertThat(product.getSearchName()).isEqualTo("cafÉ");
	}

	@DisplayName("수정이 규칙을 어기면 거절하고 값은 그대로 남는다")
	@Test
	void update_whenInvalid_throwIllegalArgumentExceptionAndKeepValues() {
		Product product = createProduct(ProductStatus.ON_SALE);

		assertThatThrownBy(() -> product.update("product", 10_000_001, null, null, ProductStatus.ON_SALE))
			.isInstanceOf(IllegalArgumentException.class);

		assertThat(product.getPrice()).isEqualTo(1000);
		assertThat(product.getDescription()).isEqualTo("description");
	}

	@DisplayName("삭제한 상품은 수정할 수 없고 값과 삭제한 때가 바뀌지 않는다")
	@Test
	void update_whenDeleted_throwIllegalStateException() {
		Product product = createProduct(ProductStatus.ON_SALE);
		product.softDelete();
		LocalDateTime deletedAt = product.getDeletedAt();

		assertThatThrownBy(() -> product.update("updated", 2000, null, null, ProductStatus.STOPPED))
			.isInstanceOf(IllegalStateException.class);

		assertThat(product.getName()).isEqualTo("product");
		assertThat(product.getPrice()).isEqualTo(1000);
		assertThat(product.getStatus()).isEqualTo(ProductStatus.ON_SALE);
		assertThat(product.getDeletedAt()).isEqualTo(deletedAt);
	}

	@DisplayName("삭제한 상품은 다시 삭제할 수 없고 삭제한 때가 바뀌지 않는다")
	@Test
	void softDelete_whenDeleted_throwIllegalStateException() {
		Product product = createProduct(ProductStatus.ON_SALE);
		product.softDelete();
		LocalDateTime deletedAt = product.getDeletedAt();

		assertThatThrownBy(product::softDelete).isInstanceOf(IllegalStateException.class);

		assertThat(product.getDeletedAt()).isEqualTo(deletedAt);
	}

	@DisplayName("판매 상태가 품절이거나 재고가 0이면 품절로 보이고, 판매 중이고 재고가 있으면 아니다")
	@Test
	void isShownSoldOut_whenSoldOutStatusOrNoStock_returnTrue() {
		Product soldOut = createProduct(ProductStatus.SOLD_OUT);
		Product onSale = createProduct(ProductStatus.ON_SALE);

		assertThat(soldOut.isShownSoldOut(10)).isTrue();
		assertThat(onSale.isShownSoldOut(0)).isTrue();
		assertThat(onSale.isShownSoldOut(1)).isFalse();
	}

	@DisplayName("판매 상태가 품절인지는 재고와 상관없이 판매 상태만 본다")
	@Test
	void isSoldOut_looksOnlyAtStatus() {
		assertThat(createProduct(ProductStatus.ON_SALE).isSoldOut()).isFalse();
		assertThat(createProduct(ProductStatus.SOLD_OUT).isSoldOut()).isTrue();
	}

	private Product createProduct(ProductStatus status) {
		return Product.create("product", 1000, "description", "https://example.com/product.png", status);
	}
}
