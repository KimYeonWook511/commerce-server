package com.commerce.order.domain;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.commerce.common.jpa.BaseTimeEntity;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tbl_order", uniqueConstraints = {
	@UniqueConstraint(name = "uk_order_member_idempotency", columnNames = {"member_id", "idempotency_key"}),
	@UniqueConstraint(name = "uk_order_in_progress_member", columnNames = {"in_progress_member_id"})
}, indexes = {
	@Index(name = "idx_order_member_id_id", columnList = "member_id,id")
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Order extends BaseTimeEntity {

	private static final int MIN_QUANTITY = 1;
	private static final int MAX_QUANTITY = 99;

	@Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

	@Version
	@Column(nullable = false)
	private Long version;

	@Column(name = "member_id", nullable = false)
	private Long memberId;

	@Column(nullable = false)
	private int totalPrice;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private OrderStatus status;

	@Column
	private String idempotencyKey;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "order_source", nullable = false)
	private OrderSource orderSource;

	/**
	 * 진행 중 자리. 결제 전인 동안만 회원 번호를 쥐고 결제 전을 떠나는 전이가 비운다. 유일 제약이 회원마다 한
	 * 주문만 쥐게 한다.
	 */
	@Column(name = "in_progress_member_id")
	private Long inProgressMemberId;

	@OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
	private List<OrderItem> orderItems = new ArrayList<>();

	private Order(Long memberId, String idempotencyKey, OrderSource orderSource) {
		this.memberId = memberId;
		this.status = OrderStatus.INIT;
		this.idempotencyKey = idempotencyKey;
		this.orderSource = orderSource;
		this.inProgressMemberId = memberId;
		this.totalPrice = 0;
	}

	/**
	 * 결제 전 주문을 만드는 하나뿐인 관문이다. 품목은 실려 온 줄 순서대로 둔다.
	 *
	 * <p>줄이 비었거나 같은 상품이 두 줄이거나 단가·수량이 범위 밖이면 요청 검사가 먼저 걸렀어야 하는 결함이라
	 * {@link IllegalArgumentException}이다. 합계를 64비트로 더해 int 범위를 넘으면 주문 금액을 담을 수 없어 서버
	 * 오류로, 합계가 본 금액과 다르면 금액이 바뀌었다는 거부로 끝낸다. 넘침을 먼저 보는 것은 넘친 합계로 비교하면
	 * 구매자가 까닭을 알 수 없는 금액 변경 거부를 계속 받기 때문이다.
	 */
	public static Order create(Long memberId, String idempotencyKey, OrderSource orderSource,
		List<OrderLine> lines, long expectedAmount) {
		Objects.requireNonNull(memberId, "memberId must not be null");
		Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
		Objects.requireNonNull(orderSource, "orderSource must not be null");
		checkLines(lines);

		long total = 0;
		for (OrderLine line : lines) {
			total += (long)line.unitPrice() * line.quantity();
		}
		if (total > Integer.MAX_VALUE) {
			throw new OrderException(OrderErrorCode.ORDER_AMOUNT_OVERFLOW);
		}
		if (total != expectedAmount) {
			throw new OrderException(OrderErrorCode.ORDER_AMOUNT_CHANGED);
		}

		Order order = new Order(memberId, idempotencyKey, orderSource);
		for (OrderLine line : lines) {
			order.addOrderItem(line.productId(), line.quantity(), line.unitPrice());
		}
		return order;
	}

	private static void checkLines(List<OrderLine> lines) {
		if (lines == null || lines.isEmpty()) {
			throw new IllegalArgumentException("Order lines must not be empty.");
		}
		Set<Long> productIds = new HashSet<>();
		for (OrderLine line : lines) {
			if (line == null || line.productId() == null || !productIds.add(line.productId())) {
				throw new IllegalArgumentException("Order lines must have distinct products.");
			}
			if (line.unitPrice() < 1) {
				throw new IllegalArgumentException("Order line unit price must be at least 1.");
			}
			if (line.quantity() < MIN_QUANTITY || line.quantity() > MAX_QUANTITY) {
				throw new IllegalArgumentException("Order line quantity must be between 1 and 99.");
			}
		}
	}

	private void addOrderItem(Long productId, int quantity, int unitPrice) {
		this.orderItems.add(OrderItem.of(this, productId, quantity, unitPrice));
		this.totalPrice += unitPrice * quantity;
	}

	/**
	 * 같은 주문 멱등 키로 다시 온 주문 생성이 이 주문과 같은 내용인지 답한다. 상품별 수량, 본 금액과 주문 금액,
	 * 주문 경로를 비교하고 품목 순서는 보지 않는다.
	 */
	public boolean matchesCreateRequest(Map<Long, Integer> quantitiesByProductId, long expectedAmount,
		OrderSource orderSource) {
		Map<Long, Integer> ordered = new HashMap<>();
		for (OrderItem orderItem : this.orderItems) {
			ordered.put(orderItem.getProductId(), orderItem.getQuantity());
		}
		return ordered.equals(quantitiesByProductId)
			&& this.totalPrice == expectedAmount
			&& this.orderSource == orderSource;
	}

	/** 결제가 완료되면 구매자의 장바구니에서 주문 수량만큼 뺄 주문인지 답한다. 장바구니에서 시작한 주문만 뺀다 */
	public boolean removesFromCartOnPayment() {
		return this.orderSource == OrderSource.CART;
	}

	/** 결제 전이고 아직 결제할 수 있는 주문인지 답한다. 만료 경계는 {@link #isUnpayable}이 정한다 */
	public boolean isInProgress(LocalDateTime now, OrderPaymentDeadline deadline, boolean hasPendingPayment) {
		return this.status == OrderStatus.INIT && !isUnpayable(now, deadline, hasPendingPayment);
	}

	/**
	 * 기존 주문 포기를 판정한다. 이미 취소면 아무것도 바꾸지 않고 그 사실을 돌려주고, 결제된 주문이거나 확인 중인
	 * 결제 시도가 있으면 거부한다. 포기할 수 있으면 부르는 쪽이 {@link #cancelBeforePayment()}로 취소한다.
	 */
	public AbandonDecision decideAbandon(boolean hasPendingPayment) {
		if (this.status == OrderStatus.CANCELED) {
			return AbandonDecision.ALREADY_CANCELED;
		}
		if (this.status != OrderStatus.INIT) {
			throw new OrderException(OrderErrorCode.ABANDON_ORDER_ALREADY_PAID);
		}
		if (hasPendingPayment) {
			throw new OrderException(OrderErrorCode.ABANDON_PAYMENT_RESULT_PENDING);
		}
		return AbandonDecision.ABANDON;
	}

	public enum AbandonDecision {
		ALREADY_CANCELED,
		ABANDON
	}

	/**
	 * 결제 전 주문을 취소한다. 결제된 주문은 이 자리로 오지 않는다 — 상태만으로는 취소할 수 있는지가
	 * 정해지지 않고 잔여수량이 남았는지에 따라 전이가 갈려, 검증·계산과 반영으로 나뉜 관문이 받는다.
	 */
	public void cancelBeforePayment() {
		if (this.status != OrderStatus.INIT) {
			throw new OrderException(OrderErrorCode.ORDER_CANCEL_NOT_ALLOWED);
		}

		this.status = OrderStatus.CANCELED;
		this.inProgressMemberId = null;
	}

	public void completePayment() {
		if (this.status == OrderStatus.PAID) {
			throw new OrderException(OrderErrorCode.ORDER_ALREADY_PAID);
		}
		if (this.status == OrderStatus.CANCELED) {
			throw new OrderException(OrderErrorCode.ORDER_CANCELED_FOR_PAYMENT);
		}
		if (this.status != OrderStatus.INIT) {
			throw new OrderException(OrderErrorCode.ORDER_INVALID_STATE_FOR_PAYMENT);
		}

		this.status = OrderStatus.PAID;
		this.inProgressMemberId = null;
	}

	/**
	 * 이 주문을 더는 결제할 수 없는지 답한다. 결제 전 주문은 만료 시점부터 결제할 수 없지만, 승인 결과를
	 * 확인 중인 시도가 있으면 그 결과가 나올 때까지 결제할 수 없다고 보지 않는다.
	 */
	public boolean isUnpayable(LocalDateTime now, OrderPaymentDeadline deadline, boolean hasPendingPayment) {
		if (this.status == OrderStatus.CANCELED) {
			return true;
		}
		return this.status == OrderStatus.INIT
			&& !hasPendingPayment
			&& !now.isBefore(deadline.expiresAt(getCreatedAt()));
	}

	/**
	 * 결제완료 주문만 취소를 받을 수 있다는 것을 검증한다. 통과하면 아무것도 돌려주지 않고, 막히면 던진다.
	 *
	 * <p>이 판정은 취소를 접수하는 트랜잭션이 주문 행을 잠그고 멱등 재생을 판정한 뒤, 취소 줄 검사보다
	 * 먼저 불려야 한다. 같은 요청 키의 환불이 이미 있는 재요청은 이 판정보다 먼저 앞선 결과를 받으므로
	 * 이 판정에 닿지 않는다 — 취소로 종착한 주문이라도 **다른** 요청 키로 오면 그 재생 판정을 지나 여기서
	 * 거부된다.
	 */
	public void checkCancellable() {
		if (this.status != OrderStatus.PAID) {
			throw new OrderException(OrderErrorCode.ORDER_NOT_CANCELLABLE);
		}
	}

	/**
	 * 취소 요청을 검증하고 이번 취소의 값어치를 계산한다. 상태를 바꾸지 않는다.
	 *
	 * <p>줄 목록이 비어 있으면 잔여가 남은 품목만 골라 그 잔여수량으로 채운다. 이미 전부 취소된 품목을
	 * 넣으면 수량 0인 줄이 되어 요청 전체가 거부되고, 품목 식별자를 모르는 호출자가 남은 품목을 영영
	 * 취소하지 못한다.
	 *
	 * <p>골랐으면 줄 목록 전체에서 잘못된 줄(같은 품목 두 줄, 이 주문에 없는 품목, 1보다 작은 수량)을 먼저
	 * 보고, 없을 때만 남은 수량을 본다.
	 *
	 * <p>주문 상태를 보지 않는다 — 취소 가능 여부는 {@link #checkCancellable()}이 따로 검증한다. 여기에
	 * 상태 가드를 두면 잔여가 하나도 없는 주문이 상태로 먼저 걸려, 확정된 줄이 없는 것을 막는 가드가
	 * 있는지 확인할 수 없게 된다.
	 */
	public OrderCancelPlan planCancellation(List<OrderCancelLine> requestedLines) {
		boolean itemsSelected = requestedLines != null && !requestedLines.isEmpty();
		List<OrderCancelLine> targetLines = itemsSelected
			? verifiedLines(requestedLines)
			: remainingLines();

		if (targetLines.isEmpty()) {
			throw new OrderException(OrderErrorCode.ORDER_NOT_CANCELLABLE);
		}

		int cancelAmount = 0;
		for (OrderCancelLine line : targetLines) {
			cancelAmount += findOrderItem(line.orderItemId()).cancellationValue(line.quantity());
		}
		return OrderCancelPlan.of(targetLines, cancelAmount, itemsSelected);
	}

	/**
	 * 검증·계산이 확정한 줄대로 취소수량을 올리고 내역을 남긴다. 요청이 품목을 골랐는지는 모든 내역 줄에
	 * 같은 값으로 남긴다. 모든 잔여가 0이 되면 그때만 취소로 전이한다.
	 *
	 * <p>여기서도 모든 줄을 먼저 훑어 확인한 뒤에 반영한다. 트랜잭션 롤백이 결과적으로 같은 것을
	 * 보장하지만 그것은 인프라이고, 한 줄이라도 걸리면 전부 거부하는 것은 주문의 규칙이라 aggregate
	 * 안에서 성립해야 한다.
	 */
	public void applyCancellation(OrderCancelPlan plan, Long refundId) {
		Objects.requireNonNull(plan, "plan must not be null");
		Objects.requireNonNull(refundId, "refundId must not be null");

		for (OrderCancelLine line : plan.lines()) {
			findOrderItem(line.orderItemId()).checkCancellable(line.quantity());
		}
		for (OrderCancelLine line : plan.lines()) {
			findOrderItem(line.orderItemId()).cancel(line.quantity(), refundId, plan.itemsSelected());
		}

		if (isFullyCancelled()) {
			this.status = OrderStatus.CANCELED;
		}
	}

	/**
	 * 그 환불로 취소한 내역이 이번 요청과 같은지 답한다. 같은 요청 키로 다시 온 요청에 앞 결과를 돌려줄지
	 * 거절할지를 이 판정이 가른다.
	 *
	 * <p>품목을 골랐는지부터 본다. 고르지 않은 요청과 같은 품목을 모두 고른 요청은 줄이 같아도 다른 요청이다.
	 * 둘 다 골랐으면 품목별 수량을 줄 순서와 상관없이 대조한다. 같은 품목이 두 줄인 요청은 앞 요청과 같을 수 없다.
	 *
	 * <p>그 환불의 내역이 하나도 없으면 고르지 않은 요청으로 본다. 취소 품목 내역을 남기기 전에 열린
	 * 환불이 그런 모습인데, 무엇을 취소했는지 알 수 없으므로 품목을 고른 요청과 같다고 판정하지 않는다.
	 */
	public boolean matchesCancellation(Long refundId, List<OrderCancelLine> requestedLines) {
		boolean requestSelected = requestedLines != null && !requestedLines.isEmpty();
		List<OrderItemCancellation> recorded = this.orderItems.stream()
			.flatMap(orderItem -> orderItem.cancellationsFor(refundId).stream())
			.toList();
		boolean previousSelected = recorded.stream().anyMatch(OrderItemCancellation::isItemsSelected);
		if (requestSelected != previousSelected) {
			return false;
		}
		if (!requestSelected) {
			return true;
		}

		Map<Long, Integer> recordedQuantities = new HashMap<>();
		for (OrderItemCancellation cancellation : recorded) {
			recordedQuantities.merge(cancellation.getOrderItem().getId(), cancellation.getQuantity(), Integer::sum);
		}
		Map<Long, Integer> requestedQuantities = new HashMap<>();
		for (OrderCancelLine line : requestedLines) {
			if (requestedQuantities.put(line.orderItemId(), line.quantity()) != null) {
				return false;
			}
		}
		return requestedQuantities.equals(recordedQuantities);
	}

	private List<OrderCancelLine> remainingLines() {
		return this.orderItems.stream()
			.filter(orderItem -> orderItem.remainingQuantity() > 0)
			.map(orderItem -> new OrderCancelLine(orderItem.getId(), orderItem.remainingQuantity()))
			.toList();
	}

	private List<OrderCancelLine> verifiedLines(List<OrderCancelLine> requestedLines) {
		Set<Long> seenItemIds = new HashSet<>();
		for (OrderCancelLine line : requestedLines) {
			if (!seenItemIds.add(line.orderItemId())) {
				throw new OrderException(OrderErrorCode.CANCEL_ITEMS_INVALID);
			}
			findOrderItem(line.orderItemId()).checkQuantityValid(line.quantity());
		}
		for (OrderCancelLine line : requestedLines) {
			findOrderItem(line.orderItemId()).checkWithinRemaining(line.quantity());
		}
		return List.copyOf(requestedLines);
	}

	private OrderItem findOrderItem(Long orderItemId) {
		return this.orderItems.stream()
			.filter(orderItem -> orderItem.getId() != null && orderItem.getId().equals(orderItemId))
			.findFirst()
			.orElseThrow(() -> new OrderException(OrderErrorCode.CANCEL_ITEMS_INVALID));
	}

	private boolean isFullyCancelled() {
		return this.orderItems.stream().allMatch(orderItem -> orderItem.remainingQuantity() == 0);
	}

}
