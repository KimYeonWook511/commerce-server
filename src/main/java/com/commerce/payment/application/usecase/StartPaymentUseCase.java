package com.commerce.payment.application.usecase;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.dto.StartPaymentResult;
import com.commerce.payment.application.port.PaymentProviderConfigReader;
import com.commerce.payment.application.port.dto.PaymentProviderConfig;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.ContentionRetry;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.PaymentStartPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제를 시작한다. 판정 → 결제 생성 → 결제창 정보 반환 순서다.
 *
 * <p>결제 행이 결제창을 띄우기 전에 먼저 생기고, 그 행이 활성 슬롯을 잡아 이중결제를 막는다. 같은 키나 같은
 * 주문으로 동시에 온 요청은 유일 제약과 낙관 락이 하나만 통과시키고, 진 요청은 처음부터 다시 판정해 이긴
 * 쪽이 커밋한 상태로 답을 받는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StartPaymentUseCase {

	private final OrderRepository orderRepository;
	private final ProductRepository productRepository;
	private final PaymentRepository paymentRepository;
	private final PaymentProviderConfigReader paymentProviderConfigReader;
	private final PaymentService paymentService;
	private final OrderPaymentDeadline orderPaymentDeadline;
	private final ContentionRetry contentionRetry;

	public StartPaymentResult start(StartPaymentCommand command) {
		if (!StringUtils.hasText(command.idempotencyKey())) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}

		Started started = contentionRetry.run("결제 시작", () -> decideAndStart(command));
		return buildResult(started.order(), started.payment());
	}

	private Started decideAndStart(StartPaymentCommand command) {
		// 그 회원의 주문만 찾는다. 남의 주문 번호를 실으면 그 주문이 있는지조차 드러나지 않는다.
		Order order = orderRepository.findByIdAndMemberIdWithItems(command.orderId(), command.memberId())
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.ORDER_NOT_FOUND));

		// 키에 묶인 시도는 주문 상태와 상관없이 그대로 돌려준다.
		Optional<Payment> existing = paymentRepository.findByMemberIdAndIdempotencyKey(
			command.memberId(), command.idempotencyKey());
		if (existing.isPresent()) {
			Payment payment = existing.get();
			payment.requireSameRequest(order.getId(), order.getTotalPrice());
			log.info("결제 시작 멱등 응답 paymentKey={} orderId={} memberId={}",
				payment.getPaymentKey(), order.getId(), command.memberId());
			return new Started(order, payment);
		}

		Optional<Payment> active = paymentRepository.findActiveByOrderId(order.getId());
		boolean awaitingResult = active.filter(payment -> payment.getStatus().isAwaitingResult()).isPresent();
		boolean unpayable = order.isUnpayable(LocalDateTime.now(), orderPaymentDeadline, awaitingResult);
		switch (PaymentStartPolicy.decide(isPaid(order), active, unpayable)) {
			case ALREADY_PAID -> throw new PaymentException(PaymentErrorCode.ORDER_ALREADY_PAID);
			case RESULT_PENDING -> throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
			case NOT_PAYABLE -> throw new PaymentException(PaymentErrorCode.ORDER_NOT_PAYABLE);
			case NEW_ATTEMPT -> {
			}
		}

		Payment created = paymentService.start(
			order.getId(), command.memberId(), command.pg(), command.idempotencyKey(), order.getTotalPrice());
		return new Started(order, created);
	}

	/** 결제 완료 뒤의 상태(접수·처리 완료)도 이미 결제된 주문이다 */
	private boolean isPaid(Order order) {
		return order.getStatus() != OrderStatus.INIT && order.getStatus() != OrderStatus.CANCELED;
	}

	private StartPaymentResult buildResult(Order order, Payment payment) {
		PaymentProviderConfig config = paymentProviderConfigReader.read(payment.getPg());
		List<OrderItem> items = order.getOrderItems();
		int productCount = items.stream().mapToInt(OrderItem::getQuantity).sum();
		int totalPayAmount = payment.getAmount();

		List<Long> productIds = items.stream().map(OrderItem::getProductId).toList();
		Map<Long, Product> productsById = productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));

		return new StartPaymentResult(
			config.clientId(),
			config.chainId(),
			payment.getPaymentKey(),
			buildProductName(items, productsById),
			productCount,
			totalPayAmount,
			totalPayAmount,
			0,
			buildReturnUrl(config.returnUrl(), payment.getPaymentKey())
		);
	}

	private record Started(Order order, Payment payment) {
	}

	private String buildProductName(List<OrderItem> items, Map<Long, Product> productsById) {
		if (items.isEmpty()) {
			throw new OrderException(OrderErrorCode.ORDER_ITEMS_EMPTY);
		}

		Product firstProduct = productsById.get(items.get(0).getProductId());
		if (firstProduct == null) {
			throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
		}
		if (items.size() == 1) {
			return firstProduct.getName();
		}
		return firstProduct.getName() + " 외 " + (items.size() - 1) + "건";
	}

	private String buildReturnUrl(String baseUrl, String paymentKey) {
		return baseUrl + "?merchantPayKey=" + paymentKey;
	}
}
