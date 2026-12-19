package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.common.time.ClockConfig;
import com.commerce.order.application.config.OrderPolicyConfig;
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderHistoryResult;
import com.commerce.order.application.dto.RefundSummaryResult;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderHistoryStatus;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderRefundSummary;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.OrderRepositoryAdapter;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.OrderHistoryPaymentReaderAdapter;
import com.commerce.payment.infrastructure.persistence.PendingPaymentReaderAdapter;
import com.commerce.payment.infrastructure.persistence.PaymentRepositoryAdapter;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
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
 * 주문 내역 조회가 주문·상품·결제 시도·환불을 실제 쿼리로 엮어 읽는지 MySQL로 확인한다. 쿼리 수가 데이터 수에 따라
 * 늘지 않는지는 실제로 나간 문장 수로만 드러난다.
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
	ClockConfig.class,
	OrderPolicyConfig.class,
	OrderQueryService.class,
	OrderRepositoryAdapter.class,
	ProductRepositoryAdapter.class,
	ProductNameReaderAdapter.class,
	PaymentRepositoryAdapter.class,
	OrderHistoryPaymentReaderAdapter.class,
	PendingPaymentReaderAdapter.class,
	PersistenceCleanupTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class
})
class OrderQueryServiceIntegrationTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 23, 12, 0);
	private static final int UNIT_PRICE = 5_000;

	/** 목록은 주문 번호, 주문과 품목, 상품 이름, 결제 시도, 환불을 한 번씩 읽는다 */
	private static final long LIST_QUERIES = 5;
	/** 주문 상세는 목록에서 주문 번호 읽기만 빠진다 */
	private static final long DETAIL_QUERIES = 4;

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
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	private PersistenceCleanupTestSupport cleanup;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	// 회원은 식별자로만 참조하고 외래 키가 없어 실제 행 없이 가상 식별자를 쓴다.
	private static long nextMemberId = 9000L;

	@AfterEach
	void tearDown() {
		cleanup.deleteAllInBatch(orderPersistence, refundPersistence, paymentPersistence, productPersistence);
	}

	@DisplayName("목록 한 번의 쿼리 수는 주문·품목·결제 시도·환불 수와 상관없이 같다")
	@Test
	void getMyOrders_issuesSameQueryCountRegardlessOfDataCount() {
		long fewMemberId = ++nextMemberId;
		long manyMemberId = ++nextMemberId;
		saveSimplePaidOrder(fewMemberId);
		for (int i = 0; i < 5; i++) {
			saveBusyPaidOrder(manyMemberId);
		}

		long fewQueries = countQueries(() -> orderQueryService.getMyOrders(fewMemberId, null, 20));
		long manyQueries = countQueries(() -> orderQueryService.getMyOrders(manyMemberId, null, 20));

		assertThat(orderQueryService.getMyOrders(manyMemberId, null, 20).orders()).hasSize(5);
		assertThat(fewQueries).isEqualTo(LIST_QUERIES);
		assertThat(manyQueries).isEqualTo(LIST_QUERIES);
	}

	@DisplayName("주문 상세 한 번의 쿼리 수는 품목·결제 시도·환불 수와 상관없이 같다")
	@Test
	void getMyOrder_issuesSameQueryCountRegardlessOfDataCount() {
		long fewMemberId = ++nextMemberId;
		long manyMemberId = ++nextMemberId;
		Order simple = saveSimplePaidOrder(fewMemberId);
		Order busy = saveBusyPaidOrder(manyMemberId);

		long fewQueries = countQueries(() -> orderQueryService.getMyOrder(fewMemberId, simple.getId()));
		long manyQueries = countQueries(() -> orderQueryService.getMyOrder(manyMemberId, busy.getId()));

		assertThat(fewQueries).isEqualTo(DETAIL_QUERIES);
		assertThat(manyQueries).isEqualTo(DETAIL_QUERIES);
	}

	@DisplayName("취소 환불과 불성립 환불은 각자의 시도에 연 금액을 더하고, 완료되지 않은 환불이 하나라도 있으면 진행 중이다")
	@Test
	void getMyOrders_whenSomeRefundsIncomplete_summarizesEachRefundPending() {
		long memberId = ++nextMemberId;
		Order order = savePaidOrder(memberId, 3);
		Refund firstRejected = saveRejectedAttempt(order, 15_000);
		saveRejectedAttempt(order, 15_000);
		Payment succeeded = saveSucceededAttempt(order);
		Refund firstCancel = openCancelRefund(succeeded, UNIT_PRICE);
		openCancelRefund(succeeded, UNIT_PRICE);
		refundPersistence.overrideStatus(firstRejected.getId(), RefundStatus.SUCCEEDED);
		refundPersistence.overrideStatus(firstCancel.getId(), RefundStatus.SUCCEEDED);

		OrderHistoryResult entry = orderQueryService.getMyOrders(memberId, null, 20).orders().getFirst();

		assertThat(entry.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(entry.cancelRefund())
			.isEqualTo(new RefundSummaryResult(UNIT_PRICE * 2, OrderRefundSummary.Status.PENDING));
		assertThat(entry.rejectedRefund())
			.isEqualTo(new RefundSummaryResult(30_000, OrderRefundSummary.Status.PENDING));
	}

	@DisplayName("합친 환불이 모두 완료되면 완료이고, 운영자 환불 대상인 환불이 끼면 진행 중이다")
	@Test
	void getMyOrder_refundSummaryStatusFollowsEachRefundRow() {
		long memberId = ++nextMemberId;
		Order order = savePaidOrder(memberId, 2);
		Refund rejected = saveRejectedAttempt(order, 10_000);
		Payment succeeded = saveSucceededAttempt(order);
		Refund cancel = openCancelRefund(succeeded, UNIT_PRICE);
		refundPersistence.overrideStatus(rejected.getId(), RefundStatus.SUCCEEDED);
		refundPersistence.overrideManualReview(cancel.getId(), RefundReviewCode.PG_REFUND_REJECTED);

		OrderHistoryDetailResult handedOver = orderQueryService.getMyOrder(memberId, order.getId());
		refundPersistence.overrideStatus(cancel.getId(), RefundStatus.SUCCEEDED);
		OrderHistoryDetailResult completed = orderQueryService.getMyOrder(memberId, order.getId());

		assertThat(handedOver.cancelRefund())
			.isEqualTo(new RefundSummaryResult(UNIT_PRICE, OrderRefundSummary.Status.PENDING));
		assertThat(handedOver.rejectedRefund())
			.isEqualTo(new RefundSummaryResult(10_000, OrderRefundSummary.Status.SUCCEEDED));
		assertThat(completed.cancelRefund())
			.isEqualTo(new RefundSummaryResult(UNIT_PRICE, OrderRefundSummary.Status.SUCCEEDED));
	}

	/** 품목 하나와 승인된 시도 하나뿐인 결제 완료 주문 */
	private Order saveSimplePaidOrder(long memberId) {
		Order order = savePaidOrder(memberId, 1);
		saveSucceededAttempt(order);
		return order;
	}

	/** 품목 셋, 받아들이지 않은 시도 둘과 그 환불, 승인된 시도와 취소 환불 둘이 있는 결제 완료 주문 */
	private Order saveBusyPaidOrder(long memberId) {
		Order order = savePaidOrder(memberId, 3);
		saveRejectedAttempt(order, 15_000);
		saveRejectedAttempt(order, 15_000);
		Payment succeeded = saveSucceededAttempt(order);
		openCancelRefund(succeeded, UNIT_PRICE);
		openCancelRefund(succeeded, UNIT_PRICE);
		return order;
	}

	/** 상품마다 하나씩 담은 결제 완료 주문 */
	private Order savePaidOrder(long memberId, int productCount) {
		OrderLine[] lines = new OrderLine[productCount];
		for (int i = 0; i < productCount; i++) {
			lines[i] = line(product("상품 " + i).getId(), 1, UNIT_PRICE);
		}
		Order order = directOrder(memberId, lines);
		order.completePayment();
		return orderRepository.save(order);
	}

	/** 승인이 드러났지만 받아들이지 않은 시도. 그때 연 환불을 함께 저장한다 */
	private Refund saveRejectedAttempt(Order order, int approvedAmount) {
		Payment payment = paymentPersistence.save(startedPayment(order));
		payment.markInProgress("pg-rejected-" + payment.getPaymentNumber(), NOW);
		Optional<Refund> refund = payment.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING,
			approvalOf(payment, approvedAmount, "pg-tx-" + payment.getPaymentNumber()));
		paymentPersistence.save(payment);
		return refundPersistence.save(refund.orElseThrow());
	}

	private Payment saveSucceededAttempt(Order order) {
		Payment payment = paymentPersistence.save(startedPayment(order));
		payment.markInProgress("pg-" + payment.getPaymentNumber(), NOW);
		payment.succeed(approvalOf(payment, order.getTotalPrice(), "pg-tx-" + payment.getPaymentNumber()));
		return paymentPersistence.save(payment);
	}

	private Refund openCancelRefund(Payment payment, int amount) {
		Payment current = paymentPersistence.findById(payment.getId()).orElseThrow();
		Refund refund = current.openRefund(Optional.empty(), current.getMemberId(), amount,
			RefundReason.ORDER_CANCELED, "refund-" + UUID.randomUUID());
		paymentPersistence.save(current);
		return refundPersistence.save(refund);
	}

	private Product product(String name) {
		return productRepository.save(Product.create(name, UNIT_PRICE, null, null, ProductStatus.ON_SALE));
	}

	private Payment startedPayment(Order order) {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return Payment.start(order.getId(), order.getMemberId(), PaymentPg.TOSSPAYMENTS,
			"PK-" + suffix, "IDEM-" + suffix, order.getTotalPrice());
	}

	private long countQueries(Runnable query) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		query.run();
		return statistics.getPrepareStatementCount();
	}
}
