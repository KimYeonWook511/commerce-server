package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 주문 만료가 대상 주문을 결제할 수 없는지 실제로 읽은 주문·결제로 다시 판정하는지 확인한다. 배치의 대상 조회는
 * 확인 중인 시도가 걸린 주문을 먼저 거르므로, 그 조회를 지난 뒤 시도가 확인 중이 된 경우는 이 반영을 직접
 * 불러서만 볼 수 있다.
 */
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	OrderPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class ExpireOrderServiceIntegrationTest {

	private static final long MEMBER_ID = 1L;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(paymentPersistence, orderPersistence, outboxPersistence);
	}

	@DisplayName("만료 시점이 지난 주문에 승인 전 결제 없이 결과를 모르는 시도만 있으면 주문도 시도도 바꾸지 않는다")
	@Test
	void expireOrder_whenOnlyUnknownPaymentAfterDeadline_leavesOrderAndPayment() {
		// given
		Order order = saveOrder();
		Payment payment = Payment.start(order.getId(), MEMBER_ID, PaymentPg.TOSSPAYMENTS,
			"PK-expire-unknown", "IDEM-expire-unknown", order.getTotalPrice());
		payment.markInProgress("pg-expire-unknown", LocalDateTime.now());
		payment.markUnknown(false, null);
		Payment unknown = paymentPersistence.save(payment);
		LocalDateTime createdAt = orderPersistence.findById(order.getId()).orElseThrow().getCreatedAt();

		// when
		expireOrderService.expireOrder(order.getId(), orderPaymentDeadline.expiresAt(createdAt).plusMinutes(10));

		// then
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		assertThat(outboxPersistence.count()).isZero();
		Payment result = paymentPersistence.findById(unknown.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(result.getActiveOrderKey()).isEqualTo(order.getId());
	}

	private Order saveOrder() {
		Order order = directOrder(MEMBER_ID, line(10L, 2, 1000));
		return orderPersistence.saveAndFlush(order);
	}
}
