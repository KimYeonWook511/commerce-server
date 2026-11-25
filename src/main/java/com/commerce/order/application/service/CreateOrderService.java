package com.commerce.order.application.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.port.CartItemRemover;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.stock.application.service.CheckStockService;
import com.commerce.stock.application.service.DecreaseStockService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class CreateOrderService {

	private final MemberRepository memberRepository;
	private final ProductRepository productRepository;
	private final OrderRepository orderRepository;
	private final CheckStockService checkStockService;
	private final DecreaseStockService decreaseStockService;
	private final CartItemRemover cartItemRemover;

	@Transactional
	public OrderCreateResult execute(OrderCreateCommand command) {
		OrderCreateCommand sortedCommand = sortItemsByProductId(command);
		return createOrderWithStockDecrease(sortedCommand);
	}

	private OrderCreateCommand sortItemsByProductId(OrderCreateCommand command) {
		List<OrderCreateItem> sortedItems = command.getItems().stream()
			.sorted(Comparator.comparing(OrderCreateItem::getProductId))
			.toList();

		return OrderCreateCommand.builder()
			.memberId(command.getMemberId())
			.idempotencyKey(command.getIdempotencyKey())
			.items(sortedItems)
			.build();
	}

	private OrderCreateResult createOrderWithStockDecrease(OrderCreateCommand command) {
		memberRepository.findById(command.getMemberId())
			.orElseThrow(() -> new MemberException(MemberErrorCode.MEMBER_NOT_FOUND));

		List<Long> productIds = extractDistinctProductIds(command);
		Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));
		if (productsById.size() != productIds.size()) {
			throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
		}

		// 품절된 상품 주문은 주문 저장과 재고 잠금 전에 돌려보낸다.
		for (OrderCreateItem item : command.getItems()) {
			checkStockService.ensureAvailable(item.getProductId(), item.getQuantity());
		}

		Order order = Order.create(command.getMemberId(), command.getIdempotencyKey());

		for (OrderCreateItem item : command.getItems()) {
			Product product = productsById.get(item.getProductId());
			if (product == null) {
				throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
			}

			order.addOrderItem(product.getId(), item.getQuantity(), product.getPrice());
		}

		orderRepository.save(order);

		cartItemRemover.removeByMemberAndProducts(command.getMemberId(), productIds);

		// 재고 행 잠금은 커밋까지 유지되므로, 인기 상품 주문이 한 줄로 서는 시간을 줄이려고 마지막에 잠근다.
		for (OrderCreateItem item : command.getItems()) {
			decreaseStockService.decrease(item.getProductId(), item.getQuantity());
		}

		log.info("주문 생성 orderId={} memberId={} itemCount={}",
			order.getId(), command.getMemberId(), command.getItems().size());

		return OrderCreateResult.from(order);
	}

	private List<Long> extractDistinctProductIds(OrderCreateCommand command) {
		return command.getItems().stream()
			.map(OrderCreateItem::getProductId)
			.distinct()
			.toList();
	}
}
