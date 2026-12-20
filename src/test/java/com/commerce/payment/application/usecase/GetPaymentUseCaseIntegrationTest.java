package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 결제 상태 조회를 실제 DB 위에서 확인한다. 보이는 상태가 시도 행과 주문 행을 함께 읽어 정해지므로 둘을
 * 실제로 저장해 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class
})
class GetPaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, outboxPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("자기 결제 번호로 조회하면 결제 대기·확인 중·완료가 금액 없이 지금 상태로 돌아온다")
	@Test
	void get_whenOwnAttempt_returnsCurrentState() {
		Member member = saveMember();
		Payment succeeded = saveSucceeded(member, saveOrder(member));
		Payment pending = saveInProgress(member, saveCanceledOrder(member));
		Payment ready = saveReady(member, saveOrder(member));

		assertThat(getPaymentUseCase.get(member.getId(), ready.getPaymentNumber()))
			.isEqualTo(new PaymentView(ready.getPaymentNumber(), VisibleState.Status.READY, null, null, null));
		assertThat(getPaymentUseCase.get(member.getId(), pending.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.PENDING);
		assertThat(getPaymentUseCase.get(member.getId(), succeeded.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	@DisplayName("실패는 거절 사유와 함께, 받아들이지 않음은 실패와 다른 상태로 돌려줄 금액과 함께 돌아온다")
	@Test
	void get_whenFailedOrRejected_distinguishesThem() {
		Member member = saveMember();
		Order failedOrder = saveCanceledOrder(member);
		Payment failed = saveInProgress(member, failedOrder);
		failed.decline("카드 한도 초과");
		paymentPersistence.save(failed);
		Order rejectedOrder = saveOrder(member);
		Payment rejected = saveInProgress(member, rejectedOrder);
		long approvedAmount = rejectedOrder.getTotalPrice() + 1_000;
		rejected.reject(PaymentCloseCode.AMOUNT_MISMATCH, approvalOf(rejected, approvedAmount, "pg-tx-rejected"));
		paymentPersistence.save(rejected);

		PaymentView failedView = getPaymentUseCase.get(member.getId(), failed.getPaymentNumber());
		PaymentView rejectedView = getPaymentUseCase.get(member.getId(), rejected.getPaymentNumber());

		assertThat(failedView)
			.isEqualTo(new PaymentView(failed.getPaymentNumber(), VisibleState.Status.FAILED, "카드 한도 초과", null, null));
		assertThat(rejectedView).isEqualTo(new PaymentView(
			rejected.getPaymentNumber(), VisibleState.Status.REJECTED, null, approvedAmount, null));
	}

	@DisplayName("결제할 수 없는 주문에 남은 결제 대기는 중단으로 조회된다")
	@Test
	void get_whenReadyAttemptOfUnpayableOrder_returnsExpired() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment ready = saveReady(member, order);
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		assertThat(getPaymentUseCase.get(member.getId(), ready.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(paymentPersistence.findById(ready.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.READY);
	}

	@DisplayName("남의 결제 번호는 완료·확인 중·결제 대기·중단이어도 없는 결제 번호와 같은 결제 없음이고 그 시도는 그대로다")
	@Test
	void get_whenAttemptOfAnotherMemberInAnyState_rejectsAsNotFoundAndKeepsAttempts() {
		Member owner = saveMember();
		Member stranger = saveMember();
		Payment succeeded = saveSucceeded(owner, saveOrder(owner));
		Payment pending = saveInProgress(owner, saveCanceledOrder(owner));
		Payment ready = saveReady(owner, saveOrder(owner));
		Payment expired = saveReady(owner, saveCanceledOrder(owner));
		expired.expire(PaymentCloseCode.SUPERSEDED);
		paymentPersistence.save(expired);

		for (Payment target : List.of(succeeded, pending, ready, expired)) {
			assertThatThrownBy(() -> getPaymentUseCase.get(stranger.getId(), target.getPaymentNumber()))
				.isInstanceOfSatisfying(PaymentException.class,
					ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
		}
		assertThatThrownBy(() -> getPaymentUseCase.get(stranger.getId(), "PAY-DOES-NOT-EXIST"))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));

		assertThat(getPaymentUseCase.get(owner.getId(), succeeded.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(getPaymentUseCase.get(owner.getId(), pending.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.PENDING);
		assertThat(getPaymentUseCase.get(owner.getId(), ready.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.READY);
		assertThat(getPaymentUseCase.get(owner.getId(), expired.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.EXPIRED);
	}

	@DisplayName("남의 결제 번호는 실패·받아들이지 않음이어도 결제 없음이고 그 시도는 그대로다")
	@Test
	void get_whenFailedOrRejectedAttemptOfAnotherMember_rejectsAsNotFoundAndKeepsAttempts() {
		Member owner = saveMember();
		Member stranger = saveMember();
		Payment failed = saveInProgress(owner, saveCanceledOrder(owner));
		failed.decline("카드 한도 초과");
		paymentPersistence.save(failed);
		Order rejectedOrder = saveOrder(owner);
		Payment rejected = saveInProgress(owner, rejectedOrder);
		rejected.reject(PaymentCloseCode.AMOUNT_MISMATCH,
			approvalOf(rejected, rejectedOrder.getTotalPrice() + 1_000, "pg-tx-rejected"));
		paymentPersistence.save(rejected);

		for (Payment target : List.of(failed, rejected)) {
			assertThatThrownBy(() -> getPaymentUseCase.get(stranger.getId(), target.getPaymentNumber()))
				.isInstanceOfSatisfying(PaymentException.class,
					ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
		}

		assertThat(getPaymentUseCase.get(owner.getId(), failed.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.FAILED);
		assertThat(getPaymentUseCase.get(owner.getId(), rejected.getPaymentNumber()).status())
			.isEqualTo(VisibleState.Status.REJECTED);
	}

	@DisplayName("결제 번호 형식이 아니면 결제 없음이다")
	@ParameterizedTest
	@ValueSource(strings = {"", "PAY-1", "PAY 0001", "PAY-0001!", "PAY-0001/"})
	void get_whenNotPaymentNumberFormat_rejectsAsNotFound(String paymentNumber) {
		Member member = saveMember();

		assertThatThrownBy(() -> getPaymentUseCase.get(member.getId(), paymentNumber))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}

	@DisplayName("결제 번호가 64자를 넘으면 결제 없음이다")
	@Test
	void get_whenPaymentNumberTooLong_rejectsAsNotFound() {
		Member member = saveMember();

		assertThatThrownBy(() -> getPaymentUseCase.get(member.getId(), "A".repeat(65)))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}

	private Payment saveReady(Member member, Order order) {
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PAY-GET-" + (++uniqueSuffix), "idem-" + uniqueSuffix, order.getTotalPrice());
		return paymentPersistence.save(payment);
	}

	private Payment saveInProgress(Member member, Order order) {
		Payment payment = saveReady(member, order);
		payment.markInProgress("pg-key-" + payment.getPaymentNumber(), LocalDateTime.now());
		return paymentPersistence.save(payment);
	}

	private Payment saveSucceeded(Member member, Order order) {
		Payment payment = saveInProgress(member, order);
		payment.succeed(approvalOf(payment, order.getTotalPrice(), "pg-tx-" + payment.getPaymentNumber()));
		order.completePayment();
		orderPersistence.saveAndFlush(order);
		return paymentPersistence.save(payment);
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("get-payment-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("get-user")));
	}

	private Order saveOrder(Member member) {
		return orderPersistence.saveAndFlush(newOrder(member));
	}

	/**
	 * 한 회원에게 결제 전 주문은 하나라 같은 회원의 주문 여럿이 필요하면 이것으로 만든다. 결제 대기 말고는 결제 시도가
	 * 보이는 상태가 주문 상태와 상관없다.
	 */
	private Order saveCanceledOrder(Member member) {
		Order order = newOrder(member);
		order.cancelBeforePayment();
		return orderPersistence.saveAndFlush(order);
	}

	private Order newOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		return directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
	}
}
