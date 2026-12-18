package com.commerce.order.infrastructure;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.JpaMemberRepository;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.JpaProductRepository;

import com.commerce.order.infrastructure.persistence.OrderRepositoryAdapter;
import jakarta.persistence.EntityManager;

@DataJpaTest
@Import({JpaConfig.class, OrderRepositoryAdapter.class})
@ActiveProfiles("test")
class OrderRepositoryJpaAdapterTest {

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private JpaMemberRepository memberRepository;

	@Autowired
	private JpaProductRepository productRepository;

	@Autowired
	private EntityManager entityManager;

	@DisplayName("주문 ID로 주문을 조회하면 주문상품을 함께 조회한다")
	@Test
	void findByIdWithItems_whenOrderExists_returnOrderWithAssociations() {
		// given
		Member member = memberRepository.save(createMember());
		Product product = productRepository.save(createProduct());
		Order order = directOrder(member.getId(), line(product.getId(), 2, product.getPrice()));
		Order saved = orderRepository.save(order);
		entityManager.flush();
		entityManager.clear();

		// when
		Order result = orderRepository.findByIdWithItems(saved.getId()).orElseThrow();

		// then
		assertThat(result.getMemberId()).isEqualTo(member.getId());
		assertThat(result.getOrderItems()).hasSize(1);
		assertThat(result.getOrderItems().getFirst().getProductId()).isEqualTo(product.getId());
		assertThat(result.getOrderItems().getFirst().getUnitPrice()).isEqualTo(product.getPrice());
	}

	@DisplayName("만료 대상 조회 시 상태와 cutoff, lastId 조건에 맞는 주문만 ID 오름차순으로 조회한다")
	@Test
	void findExpiredOrdersAfterId_whenConditionMatches_returnExpiredOrders() {
		// given
		// 한 회원에게 결제 전 주문은 하나라 결제 전 주문마다 회원을 나눈다.
		Member member = memberRepository.save(createMember());
		Member secondMember = memberRepository.save(createMember());
		Product product = productRepository.save(createProduct());

		Order first = createInitOrder(member, product);
		Order second = createInitOrder(secondMember, product);
		Order canceled = createInitOrder(member, product);
		canceled.cancelBeforePayment();

		Order savedFirst = orderRepository.save(first);
		Order savedSecond = orderRepository.save(second);
		orderRepository.save(canceled);
		entityManager.flush();

		LocalDateTime cutoff = LocalDateTime.now().plusMinutes(10);

		// when
		List<Order> results = orderRepository.findExpiredOrdersAfterId(
			OrderStatus.INIT,
			cutoff,
			savedFirst.getId(),
			10
		);

		// then
		assertThat(results).hasSize(1);
		assertThat(results.getFirst().getId()).isEqualTo(savedSecond.getId());
		assertThat(results.getFirst().getStatus()).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("만료 대상 조회 조건에 맞는 주문이 없으면 빈 리스트를 반환한다")
	@Test
	void findExpiredOrdersAfterId_whenNoMatch_returnEmptyList() {
		// given
		Member member = memberRepository.save(createMember());
		Product product = productRepository.save(createProduct());
		Order order = createInitOrder(member, product);
		orderRepository.save(order);
		entityManager.flush();

		LocalDateTime cutoff = LocalDateTime.now().minusMinutes(10);

		// when
		List<Order> results = orderRepository.findExpiredOrdersAfterId(
			OrderStatus.INIT,
			cutoff,
			0L,
			10
		);

		// then
		assertThat(results).isEmpty();
	}

	private Order createInitOrder(Member member, Product product) {
		return directOrder(member.getId(), line(product.getId(), 1, product.getPrice()));
	}

	private Order createPaidOrder(Member member, Product product) {
		Order order = createInitOrder(member, product);
		order.completePayment();
		return order;
	}

	@DisplayName("회원 주문 페이지는 그 회원의 주문만 커서보다 앞선 것부터 최신순으로 품목과 함께 읽는다")
	@Test
	void findPageByMemberIdWithItems_returnsMemberOrdersBeforeCursorLatestFirst() {
		// given
		Member member = memberRepository.save(createMember());
		Member other = memberRepository.save(createMember());
		Product product = productRepository.save(createProduct());
		Order first = orderRepository.save(createPaidOrder(member, product));
		Order second = orderRepository.save(createPaidOrder(member, product));
		Order third = orderRepository.save(createInitOrder(member, product));
		orderRepository.save(createInitOrder(other, product));
		entityManager.flush();
		entityManager.clear();

		// when
		List<Order> firstPage = orderRepository.findPageByMemberIdWithItems(member.getId(), null, 2);
		List<Order> nextPage = orderRepository.findPageByMemberIdWithItems(member.getId(), second.getId(), 2);

		// then
		assertThat(firstPage).extracting(Order::getId).containsExactly(third.getId(), second.getId());
		assertThat(nextPage).extracting(Order::getId).containsExactly(first.getId());
		assertThat(nextPage.getFirst().getOrderItems()).hasSize(1);
	}

	private Member createMember() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return Member.createUser(MemberEmail.from("order-repo-" + suffix + "@example.com"), "password123", MemberUsername.from("u" + suffix));
	}

	private Product createProduct() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return Product.create("order-repo-product-" + suffix, 1000, null, null, ProductStatus.ON_SALE);
	}
}
