package com.commerce.cart.domain;

import java.util.Objects;

import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.jpa.BaseTimeEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tbl_cart_item", uniqueConstraints = {
	@UniqueConstraint(name = "uk_cart_item_member_product", columnNames = {"member_id", "product_id"})
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class CartItem extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "member_id", nullable = false)
	private Long memberId;

	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(nullable = false)
	private int quantity;

	private CartItem(Long memberId, Long productId, int quantity) {
		this.memberId = memberId;
		this.productId = productId;
		this.quantity = quantity;
	}

	public static CartItem create(Long memberId, Long productId, int quantity) {
		Objects.requireNonNull(memberId, "memberId must not be null");
		Objects.requireNonNull(productId, "productId must not be null");
		validateQuantity(quantity);
		return new CartItem(memberId, productId, quantity);
	}

	/** 이만큼 더 담았을 때의 수량. 범위를 넘으면 거부하고 이 객체는 바꾸지 않는다 */
	public int quantityAfterAdding(int delta) {
		long next = (long)this.quantity + delta;
		validateQuantity(next);
		return (int)next;
	}

	/**
	 * 결제가 완료된 장바구니 주문의 수량만큼 뺀다. 지금 수량이 주문 수량 이하면 바꾸지 않고 비워진다고 답하고 부르는
	 * 쪽이 이 상품을 지운다. 그래서 수량이 1보다 작아지는 순간이 없다.
	 *
	 * @return 비워져 지워야 하면 true
	 */
	public boolean subtractOrdered(int orderedQuantity) {
		if (orderedQuantity < CartRules.MIN_QUANTITY) {
			throw new IllegalArgumentException("Ordered quantity must be at least 1.");
		}
		if (this.quantity <= orderedQuantity) {
			return true;
		}
		this.quantity -= orderedQuantity;
		return false;
	}

	private static void validateQuantity(long quantity) {
		if (!CartRules.isValidQuantity(quantity)) {
			throw new CartException(CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		}
	}
}
