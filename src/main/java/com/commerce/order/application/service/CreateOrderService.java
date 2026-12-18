package com.commerce.order.application.service;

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
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderLine;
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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreateOrderService {

	private final ProductRepository productRepository;
	private final OrderRepository orderRepository;
	private final CheckStockService checkStockService;
	private final DecreaseStockService decreaseStockService;

	@Transactional
	public OrderCreateResult execute(OrderCreateCommand command) {
		Optional<Order> bound = orderRepository.findByMemberIdAndIdempotencyKey(
			command.getMemberId(), command.getIdempotencyKey());
		if (bound.isPresent()) {
			return replay(bound.get(), command);
		}

		Map<Long, Product> productsById = orderableProducts(command);
		checkStockAvailable(command, productsById);

		Order order = Order.create(command.getMemberId(), command.getIdempotencyKey(), command.getOrderSource(),
			lines(command, productsById), command.getExpectedAmount());
		orderRepository.save(order);

		// 재고 행 잠금은 커밋까지 유지되므로, 인기 상품 주문이 한 줄로 서는 시간을 줄이려고 마지막에 잠근다.
		decreaseStock(command);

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

	private void decreaseStock(OrderCreateCommand command) {
		List<OrderCreateItem> byProductId = command.getItems().stream()
			.sorted(Comparator.comparing(OrderCreateItem::getProductId))
			.toList();
		for (OrderCreateItem item : byProductId) {
			try {
				decreaseStockService.decrease(item.getProductId(), item.getQuantity());
			} catch (StockException ex) {
				throw outOfStockOrRethrow(ex);
			}
		}
	}

	private static RuntimeException outOfStockOrRethrow(StockException ex) {
		if (ex.getErrorCode() == StockErrorCode.OUT_OF_STOCK || ex.getErrorCode() == StockErrorCode.STOCK_NOT_FOUND) {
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
