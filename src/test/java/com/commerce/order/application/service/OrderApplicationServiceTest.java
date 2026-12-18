package com.commerce.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.application.service.DecreaseStockBatchService;
import com.commerce.stock.application.service.StockDecreaseConcurrencyService;
import com.commerce.stock.application.dto.StockDecreaseBatchCommand;

@ExtendWith(MockitoExtension.class)
class OrderApplicationServiceTest {

	@Mock
	private MemberRepository memberRepository;

	@Mock
	private ProductRepository productRepository;

	@Mock
	private DecreaseStockService decreaseStockService;

	@Mock
	private DecreaseStockBatchService decreaseStockBatchService;

	@Mock
	private StockDecreaseConcurrencyService stockDecreaseConcurrencyService;

	@Mock
	private OrderRepository orderRepository;

	@InjectMocks
	private OrderCreateConcurrencyService orderCreateConcurrencyService;

	private final String idempotencyKey = "idempotency-key";

	@DisplayName("락 없이 주문을 생성하면 기본 차감 로직을 사용한다")
	@Test
	void createOrderWithoutLock_whenValidRequest_useDefaultDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithoutLock(command);

		// then
		then(stockDecreaseConcurrencyService).should().decrease(10L, 2);
		then(stockDecreaseConcurrencyService).should().decrease(11L, 1);
	}

	@DisplayName("동기화 차감 방식을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithSynchronized_whenValidRequest_useSynchronizedDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithSynchronized(command);

		// then
		then(stockDecreaseConcurrencyService).should().decreaseWithSynchronized(10L, 2);
		then(stockDecreaseConcurrencyService).should().decreaseWithSynchronized(11L, 1);
	}

	@DisplayName("동기화+트랜잭션 차감 방식을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithSynchronizedAndTransaction_whenValidRequest_useSynchronizedTransactionDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithSynchronizedAndTransaction(command);

		// then
		then(stockDecreaseConcurrencyService).should().decreaseWithSynchronizedAndTransaction(10L, 2);
		then(stockDecreaseConcurrencyService).should().decreaseWithSynchronizedAndTransaction(11L, 1);
	}

	@DisplayName("ReentrantLock+트랜잭션 차감 방식을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithReentrantLockAndTransaction_whenValidRequest_useReentrantLockDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithReentrantLockAndTransaction(command);

		// then
		then(stockDecreaseConcurrencyService).should().decreaseWithReentrantLockAndTransaction(10L, 2);
		then(stockDecreaseConcurrencyService).should().decreaseWithReentrantLockAndTransaction(11L, 1);
	}

	@DisplayName("낙관적 락 차감 방식을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithOptimisticLock_whenValidRequest_useOptimisticLockDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithOptimisticLock(command);

		// then
		then(stockDecreaseConcurrencyService).should().decreaseWithOptimisticLock(10L, 2);
		then(stockDecreaseConcurrencyService).should().decreaseWithOptimisticLock(11L, 1);
	}

	@DisplayName("비관적 락 차감 방식을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithPessimisticLock_whenValidRequest_usePessimisticLockDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithPessimisticLock(command);

		// then
		then(decreaseStockService).should().decrease(10L, 2);
		then(decreaseStockService).should().decrease(11L, 1);
	}

	@DisplayName("비관적 락 차감 방식(정렬)을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithPessimisticLockOrdered_whenValidRequest_usePessimisticLockDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccess(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithPessimisticLockOrdered(command);

		// then
		then(decreaseStockService).should().decrease(10L, 2);
		then(decreaseStockService).should().decrease(11L, 1);
	}

	@DisplayName("비관적 락 차감 방식(배치)을 사용해서 주문을 생성한다")
	@Test
	void createOrderWithPessimisticLockBatch_whenValidRequest_usePessimisticLockDecrease() {
		// given
		Member member = createMember(1L);
		Product product1 = createProduct(10L, "product-1", 1000);
		Product product2 = createProduct(11L, "product-2", 2000);
		OrderCreateCommand command = createDefaultRequest();
		stubForSuccessBatch(member, product1, product2);

		// when
		orderCreateConcurrencyService.createOrderWithPessimisticLockBatch(command);

		// then
		ArgumentCaptor<StockDecreaseBatchCommand> requestCaptor =
			ArgumentCaptor.forClass(StockDecreaseBatchCommand.class);
		then(decreaseStockBatchService).should().decreaseBatch(requestCaptor.capture());
		assertThat(requestCaptor.getValue().getQuantitiesByProductId())
			.containsEntry(10L, 2)
			.containsEntry(11L, 1);
	}

	private Member createMember(Long memberId) {
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "password123", MemberUsername.from("user1"));
		ReflectionTestUtils.setField(member, "id", memberId);
		return member;
	}

	private Product createProduct(Long productId, String name, int price) {
		Product product = Product.create(name, price, null, null, ProductStatus.ON_SALE);
		ReflectionTestUtils.setField(product, "id", productId);
		return product;
	}

	private OrderCreateCommand createDefaultRequest() {
		return OrderCreateCommand.builder()
			.memberId(1L)
			.idempotencyKey(idempotencyKey)
			.items(List.of(
				OrderCreateItem.builder().productId(10L).quantity(2).build(),
				OrderCreateItem.builder().productId(11L).quantity(1).build()
			))
			.build();
	}

	private void stubForSuccess(Member member, Product product1, Product product2) {
		given(memberRepository.findById(1L)).willReturn(Optional.of(member));
		given(productRepository.findById(10L)).willReturn(Optional.of(product1));
		given(productRepository.findById(11L)).willReturn(Optional.of(product2));
		given(orderRepository.save(any(Order.class))).willAnswer(invocation -> {
			Order saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 100L);
			return saved;
		});
	}

	private void stubForSuccessBatch(Member member, Product product1, Product product2) {
		given(memberRepository.findById(1L)).willReturn(Optional.of(member));
		given(productRepository.findAllById(List.of(product1.getId(), product2.getId())))
			.willReturn(List.of(product1, product2));
		given(orderRepository.save(any(Order.class))).willAnswer(invocation -> {
			Order saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 100L);
			return saved;
		});
	}

}
