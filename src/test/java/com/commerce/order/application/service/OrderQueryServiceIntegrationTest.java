package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.order.application.config.OrderPolicyConfig;
import com.commerce.order.application.dto.OrderDetailResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.OrderPaymentStatus;
import com.commerce.order.application.dto.OrderRefundStatus;
import com.commerce.order.application.dto.OrderSummaryResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.OrderRepositoryAdapter;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.OrderPaymentReaderAdapter;
import com.commerce.payment.infrastructure.persistence.PendingPaymentReaderAdapter;
import com.commerce.payment.infrastructure.persistence.PaymentRepositoryAdapter;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.product.infrastructure.persistence.ProductNameReaderAdapter;
import com.commerce.product.infrastructure.persistence.ProductRepositoryAdapter;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import jakarta.persistence.EntityManagerFactory;

/**
 * 주문 조회가 상품·결제를 실제 쿼리로 엮어 읽는지 MySQL로 확인한다. 주문 수에 따라 쿼리가 늘지 않는지는
 * 실제로 나간 문장 수로만 드러난다.
 *
 * <p>테스트 트랜잭션을 끄고 준비 데이터를 저장마다 커밋한다. 서비스가 운영처럼 자기 트랜잭션을 열고 닫아야
 * 그 경계 밖의 지연 로딩이 드러난다.
 */
@Tag("docker")
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ActiveProfiles("test")
@Import({
	JpaConfig.class,
	OrderPolicyConfig.class,
	OrderQueryService.class,
	OrderRepositoryAdapter.class,
	ProductRepositoryAdapter.class,
	ProductNameReaderAdapter.class,
	PaymentRepositoryAdapter.class,
	OrderPaymentReaderAdapter.class,
	PendingPaymentReaderAdapter.class,
	PersistenceCleanupTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class
})
class OrderQueryServiceIntegrationTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 23, 12, 0);

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@Autowired
	private OrderQueryService orderQueryService;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private ProductRepository productRepository;

	@Autowired
	private PaymentRepository paymentRepository;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	private PersistenceCleanupTestSupport cleanup;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	// 회원은 식별자로만 참조하고 외래 키가 없어 실제 행 없이 가상 식별자를 쓴다.
	private static long nextMemberId = 9000L;
	private static long nextRefundId = 9000L;

	@AfterEach
	void tearDown() {
		cleanup.deleteAllInBatch(orderPersistence, paymentPersistence, productPersistence);
	}

	@DisplayName("목록 조회의 쿼리 수는 주문 수와 상관없이 같다")
	@Test
	void getMyOrders_issuesSameQueryCountRegardlessOfOrderCount() {
		long fewMemberId = ++nextMemberId;
		long manyMemberId = ++nextMemberId;
		saveOrdersWithPayment(fewMemberId, 1);
		saveOrdersWithPayment(manyMemberId, 5);

		long fewQueries = countQueries(() -> orderQueryService.getMyOrders(fewMemberId, null, 20));
		long manyQueries = countQueries(() -> orderQueryService.getMyOrders(manyMemberId, null, 20));

		assertThat(manyQueries).isEqualTo(fewQueries);
	}

	@DisplayName("목록은 주문마다 그 주문의 마지막 결제 상태와 주문 상태를 담는다")
	@Test
	void getMyOrders_returnsEachOrdersOwnStatus() {
		long memberId = ++nextMemberId;
		Order unpaid = saveOrder(memberId, product("상품"));
		Order expired = saveOrder(memberId, product("상품"), Order::cancelBeforePayment);
		Payment expiredPayment = startedPayment(expired);
		expiredPayment.expire(PaymentCloseCode.ORDER_EXPIRED);
		paymentRepository.save(expiredPayment);
		Order cancelled = saveFullyCancelledOrderAfterRetry(memberId);

		OrderListResult result = orderQueryService.getMyOrders(memberId, null, 20);

		assertThat(result.orders())
			.extracting(OrderSummaryResult::orderId, OrderSummaryResult::status, OrderSummaryResult::paymentStatus)
			.containsExactly(
				tuple(cancelled.getId(), OrderStatus.CANCELED, OrderPaymentStatus.SUCCEEDED),
				tuple(expired.getId(), OrderStatus.CANCELED, OrderPaymentStatus.EXPIRED),
				tuple(unpaid.getId(), OrderStatus.INIT, null));
	}

	@DisplayName("취소된 주문이나 결제 기한이 지난 주문에 남은 결제 대기는 목록과 상세에서 중단으로 보인다")
	@Test
	void getMyOrders_whenReadyLeftOnUnpayableOrder_showsExpired() {
		// 한 회원에게 결제 전 주문은 하나라 결제할 수 있는 주문은 다른 회원의 것으로 본다.
		long memberId = ++nextMemberId;
		long payableMemberId = ++nextMemberId;
		Order payable = saveOrder(payableMemberId, product("상품"));
		paymentRepository.save(startedPayment(payable));
		Order overdue = saveOrder(memberId, product("상품"));
		paymentRepository.save(startedPayment(overdue));
		orderPersistence.moveCreatedAt(overdue.getId(), LocalDateTime.now().minusHours(2));
		// 결제 시작과 주문 만료가 겹치면 결제 대기를 끝내지 못한 채 주문만 취소된다.
		Order cancelled = saveOrder(memberId, product("상품"), Order::cancelBeforePayment);
		paymentRepository.save(startedPayment(cancelled));

		OrderListResult list = orderQueryService.getMyOrders(memberId, null, 20);
		OrderListResult payableList = orderQueryService.getMyOrders(payableMemberId, null, 20);
		OrderDetailResult detail = orderQueryService.getMyOrder(memberId, cancelled.getId());

		assertThat(list.orders())
			.extracting(OrderSummaryResult::orderId, OrderSummaryResult::status, OrderSummaryResult::paymentStatus)
			.containsExactly(
				tuple(cancelled.getId(), OrderStatus.CANCELED, OrderPaymentStatus.EXPIRED),
				tuple(overdue.getId(), OrderStatus.INIT, OrderPaymentStatus.EXPIRED));
		assertThat(payableList.orders())
			.extracting(OrderSummaryResult::orderId, OrderSummaryResult::status, OrderSummaryResult::paymentStatus)
			.containsExactly(tuple(payable.getId(), OrderStatus.INIT, OrderPaymentStatus.READY));
		assertThat(detail.status()).isEqualTo(OrderStatus.CANCELED);
		assertThat(detail.payment().status()).isEqualTo(OrderPaymentStatus.EXPIRED);
	}

	@DisplayName("결제 기한이 지났어도 승인 결과를 확인 중인 결제는 PENDING으로 보인다")
	@Test
	void getMyOrder_whenOverdueButPending_returnsPending() {
		long memberId = ++nextMemberId;
		Order order = saveOrder(memberId, product("상품"));
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-pending-" + order.getId(), NOW);
		paymentRepository.save(payment);
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusHours(2));

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.payment().status()).isEqualTo(OrderPaymentStatus.PENDING);
	}

	@DisplayName("돌려주기로 한 금액이 아직 다 돌아가지 않은 취소 주문은 환불 상태 PENDING으로 답한다")
	@Test
	void getMyOrder_whenRefundNotYetSucceeded_returnsPendingRefund() {
		long memberId = ++nextMemberId;
		Order cancelled = saveFullyCancelledOrderAfterRetry(memberId);

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, cancelled.getId());

		assertThat(result.status()).isEqualTo(OrderStatus.CANCELED);
		assertThat(result.items().getFirst().cancelledQuantity()).isEqualTo(2);
		assertThat(result.payment().refundSucceededAmount()).isZero();
		assertThat(result.payment().refundStatus()).isEqualTo(OrderRefundStatus.PENDING);
	}

	@DisplayName("결제를 시작하지 않은 주문은 결제 정보를 비워 답한다")
	@Test
	void getMyOrder_whenNoPayment_leavesPaymentNull() {
		long memberId = ++nextMemberId;
		Order order = saveOrder(memberId, product("결제 전 상품"));

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.payment()).isNull();
		assertThat(result.items().getFirst().productName()).isEqualTo("결제 전 상품");
	}

	@DisplayName("결제를 다시 시작했으면 마지막 시도의 상태로 답한다")
	@Test
	void getMyOrder_whenRestarted_returnsLatestAttempt() {
		long memberId = ++nextMemberId;
		Order order = saveOrder(memberId, product("상품"));
		saveAbandonedPayment(order);
		paymentRepository.save(startedPayment(order));

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.payment().status()).isEqualTo(OrderPaymentStatus.READY);
	}

	@DisplayName("승인 결과를 모르는 결제는 PENDING으로 답한다")
	@Test
	void getMyOrder_whenApprovalUnknown_returnsPending() {
		long memberId = ++nextMemberId;
		Order order = saveOrder(memberId, product("상품"));
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-unknown-" + order.getId(), NOW);
		payment.markUnknown(false, null);
		paymentRepository.save(payment);

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.payment().status()).isEqualTo(OrderPaymentStatus.PENDING);
		assertThat(result.payment().approvedAmount()).isZero();
	}

	@DisplayName("일부가 환불된 결제는 승인 금액·돌아간 금액·환불 상태를 함께 답한다")
	@Test
	void getMyOrder_whenPartlyRefunded_returnsRefundSummary() {
		long memberId = ++nextMemberId;
		Order order = saveOrder(memberId, product("상품"));
		Payment payment = succeededPayment(order);
		payment.openRefund(
			Optional.empty(), memberId, 4_000, RefundReason.ORDER_CANCELED, "refund-" + order.getId());
		// 환불을 결제사로 보내는 코드가 없어 돌아간 금액은 직접 담는다.
		ReflectionTestUtils.setField(payment, "refundSucceededAmount", 4_000);
		paymentRepository.save(payment);

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.payment().status()).isEqualTo(OrderPaymentStatus.SUCCEEDED);
		assertThat(result.payment().approvedAmount()).isEqualTo(order.getTotalPrice());
		assertThat(result.payment().refundSucceededAmount()).isEqualTo(4_000);
		assertThat(result.payment().refundStatus()).isEqualTo(OrderRefundStatus.SUCCEEDED);
	}

	@DisplayName("주문한 상품이 삭제됐어도 상품 이름을 답한다")
	@Test
	void getMyOrder_whenProductDeleted_returnsProductName() {
		long memberId = ++nextMemberId;
		Product product = product("삭제된 상품");
		Order order = saveOrder(memberId, product);
		product.softDelete();
		productRepository.save(product);

		OrderDetailResult result = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(result.items().getFirst().productName()).isEqualTo("삭제된 상품");
	}

	@DisplayName("다른 회원의 주문 번호로 상세를 요청하면 없는 주문과 같은 예외를 받는다")
	@Test
	void getMyOrder_whenOtherMembersOrder_throwsOrderNotFound() {
		long ownerId = ++nextMemberId;
		long otherId = ++nextMemberId;
		Order order = saveOrder(ownerId, product("상품"));

		assertThatThrownBy(() -> orderQueryService.getMyOrder(otherId, order.getId()))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
	}

	/** 첫 결제를 중단하고 다시 시작해 승인받은 뒤 전부 취소했다. 환불은 결제사 응답을 아직 받지 못했다 */
	private Order saveFullyCancelledOrderAfterRetry(long memberId) {
		Order order = saveOrder(memberId, product("상품"), Order::completePayment);
		saveAbandonedPayment(order);
		Payment payment = succeededPayment(order);
		payment.openRefund(
			Optional.empty(), memberId, order.getTotalPrice(), RefundReason.ORDER_CANCELED, "refund-" + order.getId());
		paymentRepository.save(payment);
		// 환불 행은 이 조회와 상관없어 저장하지 않고, 취소 내역에는 가상의 환불 식별자를 남긴다.
		order.applyCancellation(order.planCancellation(List.of()), ++nextRefundId);
		return orderRepository.save(order);
	}

	/** 결제를 시작했다가 새 결제에 자리를 내주고 끝났다. 저장이 커밋돼야 새 결제가 그 주문 자리를 잡는다 */
	private void saveAbandonedPayment(Order order) {
		Payment abandoned = startedPayment(order);
		abandoned.expire(PaymentCloseCode.SUPERSEDED);
		paymentRepository.save(abandoned);
	}

	private void saveOrdersWithPayment(long memberId, int count) {
		for (int i = 0; i < count; i++) {
			Order order = directOrder(memberId,
				line(product("상품 A").getId(), 1, 5_000),
				line(product("상품 B").getId(), 1, 5_000));
			order.completePayment();
			paymentRepository.save(succeededPayment(orderRepository.save(order)));
		}
	}

	private Order saveOrder(long memberId, Product product) {
		return saveOrder(memberId, product, order -> {
		});
	}

	/** 저장 전에 상태를 옮긴다. 한 회원에게 결제 전 주문은 하나라 같은 회원의 주문 여럿은 결제 전이 아닌 상태로 저장한다 */
	private Order saveOrder(long memberId, Product product, Consumer<Order> transition) {
		Order order = directOrder(memberId, line(product.getId(), 2, product.getPrice()));
		transition.accept(order);
		return orderRepository.save(order);
	}

	private Product product(String name) {
		return productRepository.save(Product.create(name, 5_000, null, null, ProductStatus.ON_SALE));
	}

	private Payment startedPayment(Order order) {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return Payment.start(order.getId(), order.getMemberId(), PaymentPg.TOSSPAYMENTS,
			"PK-" + suffix, "IDEM-" + suffix, order.getTotalPrice());
	}

	/** 승인까지 마친 결제. 저장하지 않는다 */
	private Payment succeededPayment(Order order) {
		Payment payment = startedPayment(order);
		payment.markInProgress("pg-" + order.getId(), NOW);
		payment.succeed(approvalOf(payment, order.getTotalPrice(), "pg-tx-" + order.getId()));
		return payment;
	}

	private long countQueries(Runnable query) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		query.run();
		return statistics.getPrepareStatementCount();
	}
}
