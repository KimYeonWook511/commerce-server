package com.commerce.order.application.service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.service.CheckStockService;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 주문 생성을 계약의 판정 순서대로 보고, 통과하면 주문을 저장한 뒤 재고를 줄인다. 장바구니는 바꾸지 않는다.
 *
 * <p>회원마다 진행 중인 주문 하나는 진행 중 자리의 유일 제약이 지킨다. 같은 회원의 다른 주문 생성이나 만료·승인
 * 직전 쓰기와 겹쳐 지면 예외를 잡지 않고 내보내, 트랜잭션 밖의 부르는 쪽이 처음부터 다시 판정한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreateOrderService {

	private final ProductRepository productRepository;
	private final OrderRepository orderRepository;
	private final CheckStockService checkStockService;
	private final DecreaseStockService decreaseStockService;
	private final PendingPaymentReader pendingPaymentReader;
	private final ExpireOrderService expireOrderService;
	private final OrderPaymentDeadline orderPaymentDeadline;

	/** {@code now}는 자리를 쥔 옛 주문이 진행 중인지 가르는 시각이자 그 주문을 만료할 때의 재고 복구 요청 시각이다 */
	@Transactional
	public OrderCreateResult execute(OrderCreateCommand command, LocalDateTime now) {
		Optional<Order> bound = orderRepository.findByMemberIdAndIdempotencyKey(
			command.getMemberId(), command.getIdempotencyKey());
		if (bound.isPresent()) {
			return replay(bound.get(), command);
		}

		orderRepository.findByInProgressMemberId(command.getMemberId())
			.ifPresent(previous -> releaseInProgressSlot(previous, now));

		Map<Long, Product> productsById = orderableProducts(command);
		checkStockAvailable(command, productsById);

		Order order = Order.create(command.getMemberId(), command.getIdempotencyKey(), command.getOrderSource(),
			lines(command, productsById), command.getExpectedAmount());
		orderRepository.save(order);

		// 재고 행 잠금은 커밋까지 유지되므로, 인기 상품 주문이 한 줄로 서는 시간을 줄이려고 마지막에 잠근다.
		decreaseStock(command, order.getId());

		log.info("주문 생성 orderId={} memberId={} itemCount={} orderSource={}",
			order.getId(), command.getMemberId(), command.getItems().size(), command.getOrderSource());

		return OrderCreateResult.from(order);
	}

	/** 같은 주문 멱등 키로 다시 온 주문 생성은 같은 내용일 때만 그 주문을 지금 상태로 돌려준다 */
	private OrderCreateResult replay(Order order, OrderCreateCommand command) {
		if (!order.matchesCreateRequest(
			quantitiesByProductId(command), command.getExpectedAmount(), command.getOrderSource())) {
			throw new OrderException(OrderErrorCode.ORDER_IDEMPOTENCY_KEY_CONFLICT);
		}
		log.info("주문 멱등 응답 orderId={} memberId={} idempotencyKey={}",
			order.getId(), command.getMemberId(), command.getIdempotencyKey());
		return OrderCreateResult.from(order);
	}

	/**
	 * 자리를 쥔 옛 주문이 진행 중이면 거부하고, 아니면 만료 배치와 같은 만료로 취소해 자리를 비운다. 이 주문
	 * 생성이 뒤에서 거부되면 이 만료도 함께 롤백된다.
	 */
	private void releaseInProgressSlot(Order previous, LocalDateTime now) {
		boolean hasPendingPayment = pendingPaymentReader.findPendingPaymentNumbers(List.of(previous.getId()))
			.containsKey(previous.getId());
		if (previous.isInProgress(now, orderPaymentDeadline, hasPendingPayment)) {
			throw new OrderException(OrderErrorCode.ORDER_IN_PROGRESS);
		}
		if (!expireOrderService.expireOrder(previous.getId(), now)) {
			// 판정 뒤 옛 주문이나 그 결제가 바뀌었다. 이긴 쪽이 커밋한 상태로 처음부터 다시 판정한다.
			throw new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED);
		}
		// 충돌 확정뿐 아니라, 자리 비우기를 새 주문 삽입보다 먼저 DB에 내보내는 순서에도 기댄다.
		orderRepository.saveChecked(previous);
		log.info("진행 중이 아닌 옛 주문을 만료하고 자리를 비움 previousOrderId={} memberId={}",
			previous.getId(), previous.getMemberId());
	}

	/** 없거나 삭제됐거나 판매 중지인 상품이 하나라도 있으면 거부한다. 판매 상태는 지금 읽은 값이다 */
	private Map<Long, Product> orderableProducts(OrderCreateCommand command) {
		List<Long> productIds = command.getItems().stream().map(OrderCreateItem::getProductId).toList();
		Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));
		for (Long productId : productIds) {
			Product product = productsById.get(productId);
			if (product == null || !product.isOrderable()) {
				throw new OrderException(OrderErrorCode.ORDER_PRODUCT_NOT_ORDERABLE);
			}
		}
		return productsById;
	}

	/**
	 * 품절 상태이거나 잠금 없이 읽은 재고가 모자라거나 재고 행이 없는 상품이 있으면 주문을 저장하기 전에
	 * 돌려보낸다. 통과해도 팔 수 있다는 보장은 아니고, 팔지 말지는 잠금을 쥔 재고 차감이 정한다.
	 */
	private void checkStockAvailable(OrderCreateCommand command, Map<Long, Product> productsById) {
		for (OrderCreateItem item : command.getItems()) {
			if (productsById.get(item.getProductId()).isSoldOut()) {
				throw new OrderException(OrderErrorCode.ORDER_OUT_OF_STOCK);
			}
			try {
				checkStockService.ensureAvailable(item.getProductId(), item.getQuantity());
			} catch (StockException ex) {
				throw outOfStockOrRethrow(ex);
			}
		}
	}

	private void decreaseStock(OrderCreateCommand command, Long orderId) {
		List<OrderCreateItem> byProductId = command.getItems().stream()
			.sorted(Comparator.comparing(OrderCreateItem::getProductId))
			.toList();
		for (OrderCreateItem item : byProductId) {
			try {
				decreaseStockService.decrease(item.getProductId(), item.getQuantity(), orderId);
			} catch (StockException ex) {
				throw outOfStockOrRethrow(ex);
			}
		}
	}

	private static RuntimeException outOfStockOrRethrow(StockException ex) {
		if (ex.getErrorCode() == StockErrorCode.STOCK_NOT_ENOUGH || ex.getErrorCode() == StockErrorCode.STOCK_NOT_FOUND) {
			return new OrderException(OrderErrorCode.ORDER_OUT_OF_STOCK, ex);
		}
		return ex;
	}

	private static List<OrderLine> lines(OrderCreateCommand command, Map<Long, Product> productsById) {
		return command.getItems().stream()
			.map(item -> new OrderLine(
				item.getProductId(), productsById.get(item.getProductId()).getPrice(), item.getQuantity()))
			.toList();
	}

	private static Map<Long, Integer> quantitiesByProductId(OrderCreateCommand command) {
		Map<Long, Integer> quantities = new HashMap<>();
		for (OrderCreateItem item : command.getItems()) {
			quantities.put(item.getProductId(), item.getQuantity());
		}
		return quantities;
	}
}
