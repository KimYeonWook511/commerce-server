package com.commerce.product.domain;

import java.math.BigInteger;
import java.time.LocalDateTime;

import com.commerce.common.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tbl_product")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Product extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = ProductRules.NAME_MAX_LENGTH)
	private String name;

	/** 상품 이름에서 영문 대문자만 소문자로 바꾼 값. 이름 검색이 이 값을 비교한다 */
	@Column(nullable = false, length = ProductRules.NAME_MAX_LENGTH)
	private String searchName;

	@Column(nullable = false)
	private int price;

	@Column(length = ProductRules.DESCRIPTION_MAX_LENGTH)
	private String description;

	@Column(length = ProductRules.IMAGE_URL_MAX_LENGTH)
	private String imageUrl;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private ProductStatus status;

	private LocalDateTime deletedAt;

	private Product(String name, int price, String description, String imageUrl, ProductStatus status) {
		assign(name, price, description, imageUrl, status);
	}

	/** 이름과 대표 사진 주소는 다듬어 담는다. 규칙을 어긴 값이면 {@link IllegalArgumentException}이다 */
	public static Product create(String name, int price, String description, String imageUrl, ProductStatus status) {
		return new Product(name, price, description, imageUrl, status);
	}

	/** {@link #create}와 같은 규칙으로 담는다. 삭제한 상품이면 {@link IllegalStateException}이다 */
	public void update(String name, int price, String description, String imageUrl, ProductStatus status) {
		validateNotDeleted();
		assign(name, price, description, imageUrl, status);
	}

	/** 삭제한 상품이면 {@link IllegalStateException}이다 */
	public void softDelete() {
		validateNotDeleted();
		this.deletedAt = LocalDateTime.now();
	}

	/** 주문할 수 있는 상품인지. 삭제됐거나 판매 중지면 아니다. 품절은 따로 {@link #isSoldOut()}이 답한다 */
	public boolean isOrderable() {
		return deletedAt == null && status != ProductStatus.STOPPED;
	}

	/** 판매 상태만 본다. 재고까지 보는 판정은 {@link #isShownSoldOut(int)}이다 */
	public boolean isSoldOut() {
		return status == ProductStatus.SOLD_OUT;
	}

	/** 판매 상태가 품절이거나 재고가 없으면 품절로 보인다. 재고 행이 없는 상품은 수량 0으로 넘긴다 */
	public boolean isShownSoldOut(int stockQuantity) {
		return isSoldOut() || stockQuantity <= 0;
	}

	public boolean isPubliclyVisible() {
		return deletedAt == null && status.isPubliclyVisible();
	}

	private void assign(String name, int price, String description, String imageUrl, ProductStatus status) {
		String trimmedName = ProductRules.trim(name);
		String trimmedImageUrl = ProductRules.trim(imageUrl);
		validateName(trimmedName);
		validatePrice(price);
		validateDescription(description);
		validateImageUrl(trimmedImageUrl);
		validateStatus(status);

		this.name = trimmedName;
		this.searchName = ProductRules.toSearchName(trimmedName);
		this.price = price;
		this.description = description;
		this.imageUrl = trimmedImageUrl;
		this.status = status;
	}

	private void validateNotDeleted() {
		if (deletedAt != null) {
			throw new IllegalStateException("Deleted product cannot be changed.");
		}
	}

	private void validateName(String name) {
		if (!ProductRules.isValidName(name)) {
			throw new IllegalArgumentException("Product name must be 1 to 50 characters after trimming.");
		}
	}

	private void validatePrice(int price) {
		if (!ProductRules.isValidPrice(BigInteger.valueOf(price))) {
			throw new IllegalArgumentException("Product price must be between 1 and 10000000.");
		}
	}

	private void validateDescription(String description) {
		if (description != null && !ProductRules.isValidDescription(description)) {
			throw new IllegalArgumentException("Product description must be null or up to 2000 characters, not only spaces.");
		}
	}

	private void validateImageUrl(String imageUrl) {
		if (imageUrl != null && !ProductRules.isValidImageUrl(imageUrl)) {
			throw new IllegalArgumentException("Product image URL must be null or an https:// URL up to 500 characters.");
		}
	}

	private void validateStatus(ProductStatus status) {
		if (status == null) {
			throw new IllegalArgumentException("Product status is required.");
		}
	}

}
