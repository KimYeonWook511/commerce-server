package com.commerce.order.application.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.service.StockDecreaseConcurrencyService;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.application.service.DecreaseStockBatchService;
import com.commerce.stock.application.dto.StockDecreaseBatchCommand;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateConcurrencyService {

	private final MemberRepository memberRepository;
	private final ProductRepository productRepository;
	private final OrderRepository orderRepository;
	private final DecreaseStockService decreaseStockService;
	private final DecreaseStockBatchService decreaseStockBatchService;
	private final StockDecreaseConcurrencyService stockDecreaseConcurrencyService;

	@Transactional
	public OrderCreateResult createOrderWithoutLock(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, stockDecreaseConcurrencyService::decrease, "without-lock");
	}

	@Transactional
	public OrderCreateResult createOrderWithSynchronized(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, stockDecreaseConcurrencyService::decreaseWithSynchronized, "synchronized");
	}

	@Transactional
	public OrderCreateResult createOrderWithSynchronizedAndTransaction(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, stockDecreaseConcurrencyService::decreaseWithSynchronizedAndTransaction, "synchronized-tx");
	}

	@Transactional
	public OrderCreateResult createOrderWithReentrantLockAndTransaction(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, stockDecreaseConcurrencyService::decreaseWithReentrantLockAndTransaction, "reentrant-tx");
	}

	@Transactional
	public OrderCreateResult createOrderWithOptimisticLock(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, stockDecreaseConcurrencyService::decreaseWithOptimisticLock, "optimistic");
	}

	@Transactional
	public OrderCreateResult createOrderWithPessimisticLock(OrderCreateCommand command) {
		return createOrderWithStockDecrease(command, decreaseStockService::decrease, "pessimistic");
	}

	@Transactional
	public OrderCreateResult createOrderWithPessimisticLockOrdered(OrderCreateCommand command) {
		OrderCreateCommand sortedCommand = OrderCreateCommand.builder()
			.memberId(command.getMemberId())
			.idempotencyKey(command.getIdempotencyKey())
			.items(command.getItems().stream()
				.sorted((left, right) -> left.getProductId().compareTo(right.getProductId()))
				.toList())
			.build();
		return createOrderWithStockDecrease(sortedCommand, decreaseStockService::decrease, "pessimistic-ordered");
	}

	@Transactional
	public OrderCreateResult createOrderWithPessimisticLockBatch(OrderCreateCommand command) {
		memberRepository.findById(command.getMemberId())
			.orElseThrow(() -> new MemberException(MemberErrorCode.MEMBER_NOT_FOUND));

		Map<Long, Integer> quantitiesByProductId = mergeQuantities(command);
		List<Long> productIds = quantitiesByProductId.keySet().stream()
			.toList();

		Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));
		if (productsById.size() != productIds.size()) {
			throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
		}

		decreaseStockBatchService.decreaseBatch(StockDecreaseBatchCommand.from(quantitiesByProductId));

		List<OrderLine> lines = new ArrayList<>();
		for (OrderCreateItem item : command.getItems()) {
			Product product = productsById.get(item.getProductId());
			if (product == null) {
				throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
			}
			lines.add(new OrderLine(product.getId(), product.getPrice(), item.getQuantity()));
		}

		Order order = directOrder(command.getMemberId(), lines);
		orderRepository.save(order);

		log.info("주문 생성 orderId={} memberId={} itemCount={} strategy={}",
			order.getId(), command.getMemberId(), command.getItems().size(), "pessimistic-batch");

		return OrderCreateResult.from(order);
	}

	private OrderCreateResult createOrderWithStockDecrease(
		OrderCreateCommand command,
		BiConsumer<Long, Integer> stockDecrease,
		String strategy
	) {
		memberRepository.findById(command.getMemberId())
			.orElseThrow(() -> new MemberException(MemberErrorCode.MEMBER_NOT_FOUND));

		List<OrderLine> lines = new ArrayList<>();
		for (OrderCreateItem item : command.getItems()) {
			Product product = productRepository.findById(item.getProductId())
				.orElseThrow(() -> new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND));

			stockDecrease.accept(product.getId(), item.getQuantity());
			lines.add(new OrderLine(product.getId(), product.getPrice(), item.getQuantity()));
		}

		Order order = directOrder(command.getMemberId(), lines);
		orderRepository.save(order);

		log.info("주문 생성 orderId={} memberId={} itemCount={} strategy={}",
			order.getId(), command.getMemberId(), command.getItems().size(), strategy);

		return OrderCreateResult.from(order);
	}

	/** 재고 차감 방식만 비교하는 실험이라 바로 주문으로, 새 멱등 키와 계산한 합계를 본 금액으로 만든다 */
	private static Order directOrder(Long memberId, List<OrderLine> lines) {
		long total = lines.stream().mapToLong(line -> (long)line.unitPrice() * line.quantity()).sum();
		return Order.create(memberId, UUID.randomUUID().toString(), OrderSource.DIRECT, lines, total);
	}

	private Map<Long, Integer> mergeQuantities(OrderCreateCommand command) {
		Map<Long, Integer> quantities = new HashMap<>();
		for (OrderCreateItem item : command.getItems()) {
			quantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);
		}
		return quantities;
	}
}
