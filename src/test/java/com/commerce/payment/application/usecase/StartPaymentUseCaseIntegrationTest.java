package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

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

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.dto.StartPaymentCommand;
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
 * 결제 시작 경로를 실제 DB 위에서 확인한다. 활성 슬롯 유일 제약과 멱등키 유일 제약이 이 흐름의 뼈대라
 * 대역으로는 거동이 재현되지 않는다.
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
class StartPaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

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

	@DisplayName("결제를 시작하면 결제창을 띄우기 전에 결제 행이 먼저 생기고 활성 슬롯을 잡는다")
	@Test
	void start_whenOrderIsPayable_createsReadyPaymentHoldingActiveSlot() {
		Member member = saveMember();
		Order order = saveOrder(member, 2);

		PaymentView result = startPaymentUseCase.start(command(member, order, "idem-1"));

		Payment payment = paymentPersistence.findByPaymentNumber(result.paymentNumber()).orElseThrow();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(payment.getActiveOrderKey()).isEqualTo(order.getId());
		assertThat(payment.getMemberId()).isEqualTo(member.getId());
		assertThat(payment.getAmount()).isEqualTo(order.getTotalPrice());
		assertThat(payment.getIdempotencyKey()).isEqualTo("idem-1");
		assertThat(payment.getPgPaymentKey()).isNull();
	}

	@DisplayName("결제 전인 자기 주문에 결제를 시작하면 결제 번호와 결제 금액이 결제 대기로 돌아온다")
	@Test
	void start_whenOrderIsPayable_returnsPaymentNumberAndAmount() {
		Member member = saveMember();
		Order order = saveOrder(member, 2);

		PaymentView result = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(result.paymentNumber()).matches("[A-Za-z0-9_=-]{6,64}");
		assertThat(result.status()).isEqualTo(VisibleState.Status.READY);
		assertThat(result.amount()).isEqualTo(order.getTotalPrice());
		assertThat(result.failureReason()).isNull();
		assertThat(result.refundAmount()).isNull();
	}

	@DisplayName("결제를 다시 요청하면 앞 행이 자리를 내주고 새 행과 새 키가 생긴다")
	@Test
	void start_whenRequestedAgain_supersedesPreviousAndIssuesNewKey() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);

		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		PaymentView second = startPaymentUseCase.start(command(member, order, "idem-2"));

		assertThat(second.paymentNumber()).isNotEqualTo(first.paymentNumber());
		assertThat(second.status()).isEqualTo(VisibleState.Status.READY);
		assertThat(getPaymentUseCase.get(member.getId(), first.paymentNumber()).status())
			.isEqualTo(VisibleState.Status.EXPIRED);

		Payment previous = paymentPersistence.findByPaymentNumber(first.paymentNumber()).orElseThrow();
		assertThat(previous.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(previous.getCloseCode()).isEqualTo(PaymentCloseCode.SUPERSEDED);
		assertThat(previous.getActiveOrderKey()).isNull();

		Payment current = paymentPersistence.findByPaymentNumber(second.paymentNumber()).orElseThrow();
		assertThat(current.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(current.getActiveOrderKey()).isEqualTo(order.getId());
	}

	@DisplayName("남의 주문으로는 결제를 시작할 수 없고 결제 행도 생기지 않는다")
	@Test
	void start_whenOrderBelongsToAnotherMember_rejectsWithoutCreatingPayment() {
		Member owner = saveMember();
		Member stranger = saveMember();
		Order order = saveOrder(owner, 1);

		assertThatThrownBy(() -> startPaymentUseCase.start(command(stranger, order, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_FOUND));

		assertThat(paymentPersistence.count()).isZero();
	}

	@DisplayName("앞 결제가 실패로 끝났으면 다음 시도가 슬롯을 잡는다")
	@Test
	void start_whenPreviousPaymentFailed_letsNextAttemptTakeSlot() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		Payment failed = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-failed", "idem-failed", order.getTotalPrice());
		failed.markInProgress("pg-payment-1", LocalDateTime.now());
		failed.decline("거절");
		paymentPersistence.save(failed);

		PaymentView result = startPaymentUseCase.start(command(member, order, "idem-1"));

		Payment current = paymentPersistence.findByPaymentNumber(result.paymentNumber()).orElseThrow();
		assertThat(current.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(current.getActiveOrderKey()).isEqualTo(order.getId());
	}

	@DisplayName("승인 결과를 모르는 결제가 걸린 주문에는 새 결제를 시작할 수 없다")
	@Test
	void start_whenApprovalResultUnknown_rejectsWithoutCreatingPayment() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		Payment unknown = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-unknown", "idem-unknown", order.getTotalPrice());
		unknown.markInProgress("pg-payment-1", LocalDateTime.now());
		unknown.markUnknown(false, null);
		paymentPersistence.save(unknown);

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-1")))
			.isInstanceOf(PaymentException.class)
			.hasMessage(PaymentErrorCode.PAYMENT_RESULT_PENDING.getMessage());

		assertThat(paymentPersistence.count()).isEqualTo(1);
		assertThat(paymentPersistence.findActiveByOrderId(order.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("만료된 주문에는 결제를 다시 시작할 수 없고 새 결제 행도 생기지 않는다")
	@Test
	void start_whenOrderExpired_rejectsWithoutCreatingPayment() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		startPaymentUseCase.start(command(member, order, "idem-before-expiry"));
		expireOrderService.expireOrder(order.getId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()));
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-after-expiry")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_PAYABLE));

		assertThat(paymentPersistence.count()).isEqualTo(1);
		assertThat(paymentPersistence.findActiveByOrderId(order.getId())).isEmpty();
	}

	@DisplayName("같은 멱등키로 다시 요청하면 앞서 만든 결제가 그대로 돌아오고 시도가 하나다")
	@Test
	void start_whenSameIdempotencyKeyRepeated_returnsPreviousPayment() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);

		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		PaymentView second = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(second.paymentNumber()).isEqualTo(first.paymentNumber());
		assertThat(paymentPersistence.count()).isEqualTo(1);
		// 같은 키로 다시 보낸 요청이 그 시도를 새 결제 시작으로 보고 끝내지 않는다.
		Payment payment = paymentPersistence.findByPaymentNumber(first.paymentNumber()).orElseThrow();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(payment.getActiveOrderKey()).isEqualTo(order.getId());
	}

	@DisplayName("다른 회원이 같은 멱등키를 보내도 앞 회원의 결제가 돌아오지 않는다")
	@Test
	void start_whenAnotherMemberSendsSameKey_doesNotReturnOthersPayment() {
		Member first = saveMember();
		Member second = saveMember();
		Order firstOrder = saveOrder(first, 1);
		Order secondOrder = saveOrder(second, 1);

		PaymentView firstResult = startPaymentUseCase.start(command(first, firstOrder, "shared-key"));
		PaymentView secondResult = startPaymentUseCase.start(command(second, secondOrder, "shared-key"));

		assertThat(secondResult.paymentNumber()).isNotEqualTo(firstResult.paymentNumber());
		Payment secondPayment = paymentPersistence.findByPaymentNumber(secondResult.paymentNumber()).orElseThrow();
		assertThat(secondPayment.getMemberId()).isEqualTo(second.getId());
		assertThat(secondPayment.getOrderId()).isEqualTo(secondOrder.getId());
	}

	@DisplayName("같은 멱등키에 다른 주문을 실어 보내면 앞 주문의 결제창 값을 돌려주지 않고 거절한다")
	@Test
	void start_whenSameKeyCarriesAnotherOrder_rejects() {
		Member member = saveMember();
		Order first = saveOrder(member, 1);
		startPaymentUseCase.start(command(member, first, "idem-1"));
		// 한 회원에게 결제 전 주문은 하나라 다음 주문 전에 앞 주문을 결제 완료로 내보낸다.
		orderPersistence.completePayment(first.getId());
		Order second = saveOrder(member, 1);

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, second, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_IDEMPOTENCY_KEY_CONFLICT));

		assertThat(paymentPersistence.count()).isEqualTo(1);
		assertThat(paymentPersistence.findActiveByOrderId(second.getId())).isEmpty();
	}

	@DisplayName("대소문자만 다른 멱등키로 다른 주문의 결제를 시작하면 거절되지 않고 그 주문의 새 시도가 생긴다")
	@Test
	void start_whenKeyDiffersOnlyInCaseForAnotherOrder_createsNewAttempt() {
		Member member = saveMember();
		Order first = saveOrder(member, 1);
		PaymentView firstResult = startPaymentUseCase.start(command(member, first, "abcDEF"));
		// 한 회원에게 결제 전 주문은 하나라 다음 주문 전에 앞 주문을 결제 완료로 내보낸다.
		orderPersistence.completePayment(first.getId());
		Order second = saveOrder(member, 1);

		PaymentView secondResult = startPaymentUseCase.start(command(member, second, "abcdef"));

		assertThat(secondResult.paymentNumber()).isNotEqualTo(firstResult.paymentNumber());
		Payment secondPayment = paymentPersistence.findByPaymentNumber(secondResult.paymentNumber()).orElseThrow();
		assertThat(secondPayment.getOrderId()).isEqualTo(second.getId());
		assertThat(secondPayment.getIdempotencyKey()).isEqualTo("abcdef");
		assertThat(secondPayment.getActiveOrderKey()).isEqualTo(second.getId());
	}

	@DisplayName("결과를 확인 중인 시도가 있는 주문에 새 결제 시작을 보내면 결과 확인 중이라는 거부를 받는다")
	@Test
	void start_whenApprovalInProgress_rejectsWithResultPending() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		Payment inProgress = saveInProgressPayment(member, order, "idem-in-progress");

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_RESULT_PENDING));

		assertThat(paymentPersistence.findById(inProgress.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("만료 시점이 지났어도 확인 중인 시도가 있으면 다시 주문하라는 거부가 아니라 결과 확인 중이라는 거부를 받는다")
	@Test
	void start_whenDeadlinePassedButApprovalInProgress_rejectsWithResultPending() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		saveInProgressPayment(member, order, "idem-in-progress");
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_RESULT_PENDING));
	}

	@DisplayName("만료 시점이 지난 결제 전 주문은 아직 취소되지 않았어도 결제할 수 없다는 거부를 받고 결제 대기가 그대로다")
	@Test
	void start_whenDeadlinePassedWithReadyAttempt_rejectsWithNotPayable() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView ready = startPaymentUseCase.start(command(member, order, "idem-before-deadline"));
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-after-deadline")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_PAYABLE));

		assertThat(paymentPersistence.findByPaymentNumber(ready.paymentNumber()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.READY);
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("결제가 완료된 주문에 새 결제 시작을 보내면 이미 결제된 주문이라는 거부를 받는다")
	@Test
	void start_whenOrderPaid_rejectsWithAlreadyPaid() {
		Member member = saveMember();
		Order order = savePaidOrder(member);

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_ALREADY_PAID));

		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("없는 주문에 결제 시작을 보내면 남의 주문과 같은 주문 없음을 받는다")
	@Test
	void start_whenOrderDoesNotExist_rejectsWithOrderNotFound() {
		Member member = saveMember();

		assertThatThrownBy(() -> startPaymentUseCase.start(
			new StartPaymentCommand(member.getId(), Long.MAX_VALUE, PaymentPg.TOSSPAYMENTS, "idem-1")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_FOUND));

		assertThat(paymentPersistence.count()).isZero();
	}

	@DisplayName("남의 주문이 결제 완료·결제 대기·확인 중·만료여도 주문 없음을 받고 그 주문의 시도는 그대로다")
	@Test
	void start_whenOrderOfAnotherMemberInAnyState_rejectsWithOrderNotFoundAndKeepsAttempts() {
		// 한 회원에게 결제 전 주문은 하나라 결제 대기와 확인 중인 주문은 주인을 나눈다.
		Member owner = saveMember();
		Member pendingOwner = saveMember();
		Member stranger = saveMember();
		Order paid = savePaidOrder(owner);
		Order expired = saveOrder(owner, 1);
		startPaymentUseCase.start(command(owner, expired, "owner-expired"));
		expireOrderService.expireOrder(expired.getId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()));
		Order ready = saveOrder(owner, 1);
		PaymentView readyAttempt = startPaymentUseCase.start(command(owner, ready, "owner-ready"));
		Order pending = saveOrder(pendingOwner, 1);
		Payment pendingAttempt = saveInProgressPayment(pendingOwner, pending, "owner-pending");

		for (Order target : List.of(paid, ready, pending, expired)) {
			assertThatThrownBy(() -> startPaymentUseCase.start(command(stranger, target, "stranger-" + target.getId())))
				.isInstanceOfSatisfying(PaymentException.class,
					ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_FOUND));
		}

		assertThat(paymentPersistence.findByPaymentNumber(readyAttempt.paymentNumber()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.READY);
		assertThat(paymentPersistence.findById(pendingAttempt.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(paymentPersistence.findAll()).noneMatch(payment -> payment.getMemberId().equals(stranger.getId()));
	}

	@DisplayName("다른 회원이 쓴 멱등키에 그 회원의 주문을 실어 보내면 주문 없음을 받고 그 회원의 시도는 그대로다")
	@Test
	void start_whenSameKeyCarriesOrderOfMemberWhoUsedIt_rejectsWithOrderNotFound() {
		Member owner = saveMember();
		Member stranger = saveMember();
		Order order = saveOrder(owner, 1);
		PaymentView ownerAttempt = startPaymentUseCase.start(command(owner, order, "shared-key"));

		assertThatThrownBy(() -> startPaymentUseCase.start(command(stranger, order, "shared-key")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_FOUND));

		Payment kept = paymentPersistence.findByPaymentNumber(ownerAttempt.paymentNumber()).orElseThrow();
		assertThat(kept.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("결제가 완료된 주문은 만료 시점이 지났어도 이미 결제된 주문이라는 거부를 받고 새 시도가 생기지 않는다")
	@Test
	void start_whenOrderPaidAndDeadlinePassed_rejectsWithAlreadyPaid() {
		Member member = saveMember();
		Order order = savePaidOrder(member);
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-after-deadline")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_ALREADY_PAID));

		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("결제할 수 없는 주문에 결제를 시작하면 다시 주문하라는 거부를 받고 결제 대기였던 시도는 중단으로 조회된다")
	@Test
	void start_whenOrderUnpayable_rejectsAndReadyAttemptLooksExpired() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView ready = startPaymentUseCase.start(command(member, order, "idem-before-deadline"));
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		assertThatThrownBy(() -> startPaymentUseCase.start(command(member, order, "idem-after-deadline")))
			.isInstanceOfSatisfying(PaymentException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.ORDER_NOT_PAYABLE));

		assertThat(getPaymentUseCase.get(member.getId(), ready.paymentNumber()).status())
			.isEqualTo(VisibleState.Status.EXPIRED);
	}

	@DisplayName("같은 멱등키로 다시 보냈을 때 주문을 결제할 수 없게 됐으면 결제 대기였던 그 시도가 중단으로 돌아온다")
	@Test
	void start_whenSameKeyRepeatedAfterOrderBecameUnpayable_returnsAttemptAsExpired() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));

		PaymentView repeated = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(repeated.paymentNumber()).isEqualTo(first.paymentNumber());
		assertThat(repeated.status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(repeated.amount()).isEqualTo(order.getTotalPrice());
	}

	@DisplayName("같은 멱등키로 다시 보냈을 때 주문 만료로 그 시도가 끝났으면 거부가 아니라 중단을 받는다")
	@Test
	void start_whenSameKeyRepeatedAfterOrderExpired_returnsExpiredAttempt() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		expireOrderService.expireOrder(order.getId(), orderPaymentDeadline.expiresAt(LocalDateTime.now()));

		PaymentView repeated = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(repeated.paymentNumber()).isEqualTo(first.paymentNumber());
		assertThat(repeated.status()).isEqualTo(VisibleState.Status.EXPIRED);
	}

	@DisplayName("같은 멱등키로 다시 보냈을 때 그 시도가 실패로 끝났으면 거절 사유와 함께 실패를 받는다")
	@Test
	void start_whenSameKeyRepeatedAfterAttemptFailed_returnsFailedWithReason() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		Payment payment = paymentPersistence.findByPaymentNumber(first.paymentNumber()).orElseThrow();
		payment.markInProgress("pg-key-1", LocalDateTime.now());
		payment.decline("카드 한도 초과");
		paymentPersistence.save(payment);

		PaymentView repeated = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(repeated.paymentNumber()).isEqualTo(first.paymentNumber());
		assertThat(repeated.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(repeated.failureReason()).isEqualTo("카드 한도 초과");
		assertThat(paymentPersistence.count()).isEqualTo(1);
	}

	@DisplayName("같은 멱등키로 다시 보냈을 때 그 시도로 주문이 결제 완료됐으면 거부가 아니라 완료를 받는다")
	@Test
	void start_whenSameKeyRepeatedAfterOrderPaid_returnsSucceeded() {
		Member member = saveMember();
		Order order = saveOrder(member, 1);
		PaymentView first = startPaymentUseCase.start(command(member, order, "idem-1"));
		Payment payment = paymentPersistence.findByPaymentNumber(first.paymentNumber()).orElseThrow();
		payment.markInProgress("pg-key-1", LocalDateTime.now());
		payment.succeed(approvalOf(payment, order.getTotalPrice(), "pg-tx-1"));
		paymentPersistence.save(payment);
		order.completePayment();
		orderPersistence.saveAndFlush(order);

		PaymentView repeated = startPaymentUseCase.start(command(member, order, "idem-1"));

		assertThat(repeated.paymentNumber()).isEqualTo(first.paymentNumber());
		assertThat(repeated.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(repeated.amount()).isEqualTo(order.getTotalPrice());
	}

	@DisplayName("같은 멱등키로 다시 보냈을 때 그 시도가 확인 중·받아들이지 않음·새 결제 시작으로 중단이면 거부가 아니라 결제 상태 조회와 같은 상태를 받는다")
	@Test
	void start_whenSameKeyRepeatedForPendingRejectedOrSupersededAttempt_returnsCurrentState() {
		// 한 회원에게 결제 전 주문은 하나라 시도마다 회원을 나눈다.
		Member member = saveMember();
		Member rejectedMember = saveMember();
		Member supersededMember = saveMember();
		Order pendingOrder = saveOrder(member, 1);
		PaymentView pending = startPaymentUseCase.start(command(member, pendingOrder, "idem-pending"));
		Payment pendingAttempt = paymentPersistence.findByPaymentNumber(pending.paymentNumber()).orElseThrow();
		pendingAttempt.markInProgress("pg-key-pending", LocalDateTime.now());
		paymentPersistence.save(pendingAttempt);

		Order rejectedOrder = saveOrder(rejectedMember, 1);
		PaymentView rejected = startPaymentUseCase.start(command(rejectedMember, rejectedOrder, "idem-rejected"));
		Payment rejectedAttempt = paymentPersistence.findByPaymentNumber(rejected.paymentNumber()).orElseThrow();
		rejectedAttempt.markInProgress("pg-key-rejected", LocalDateTime.now());
		long approvedAmount = rejectedOrder.getTotalPrice() + 1_000;
		rejectedAttempt.reject(PaymentCloseCode.AMOUNT_MISMATCH,
			approvalOf(rejectedAttempt, approvedAmount, "pg-tx-rejected"));
		paymentPersistence.save(rejectedAttempt);

		Order supersededOrder = saveOrder(supersededMember, 1);
		PaymentView superseded = startPaymentUseCase.start(
			command(supersededMember, supersededOrder, "idem-superseded"));
		startPaymentUseCase.start(command(supersededMember, supersededOrder, "idem-current"));
		long attemptsBefore = paymentPersistence.count();

		PaymentView repeatedPending = startPaymentUseCase.start(command(member, pendingOrder, "idem-pending"));
		PaymentView repeatedRejected = startPaymentUseCase.start(command(rejectedMember, rejectedOrder, "idem-rejected"));
		PaymentView repeatedSuperseded = startPaymentUseCase.start(
			command(supersededMember, supersededOrder, "idem-superseded"));

		assertThat(repeatedPending.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(repeatedRejected.status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(repeatedRejected.refundAmount()).isEqualTo(approvedAmount);
		assertThat(repeatedSuperseded.status()).isEqualTo(VisibleState.Status.EXPIRED);
		Map<PaymentView, Member> owners = Map.of(
			repeatedPending, member, repeatedRejected, rejectedMember, repeatedSuperseded, supersededMember);
		for (PaymentView repeated : List.of(repeatedPending, repeatedRejected, repeatedSuperseded)) {
			PaymentView viewed = getPaymentUseCase.get(owners.get(repeated).getId(), repeated.paymentNumber());
			assertThat(repeated.status()).isEqualTo(viewed.status());
			assertThat(repeated.failureReason()).isEqualTo(viewed.failureReason());
			assertThat(repeated.refundAmount()).isEqualTo(viewed.refundAmount());
		}
		assertThat(List.of(repeatedPending, repeatedRejected, repeatedSuperseded))
			.extracting(PaymentView::paymentNumber)
			.containsExactly(pending.paymentNumber(), rejected.paymentNumber(), superseded.paymentNumber());
		assertThat(paymentPersistence.count()).isEqualTo(attemptsBefore);
	}

	private StartPaymentCommand command(Member member, Order order, String idempotencyKey) {
		return new StartPaymentCommand(member.getId(), order.getId(), PaymentPg.TOSSPAYMENTS, idempotencyKey);
	}

	private Payment saveInProgressPayment(Member member, Order order, String idempotencyKey) {
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-" + idempotencyKey + "-" + (++uniqueSuffix), idempotencyKey, order.getTotalPrice());
		payment.markInProgress("pg-" + idempotencyKey, LocalDateTime.now());
		return paymentPersistence.save(payment);
	}

	private Order savePaidOrder(Member member) {
		Order order = saveOrder(member, 1);
		Payment payment = saveInProgressPayment(member, order, "idem-paid-" + (++uniqueSuffix));
		payment.succeed(approvalOf(payment, order.getTotalPrice(), "pg-tx-" + uniqueSuffix));
		paymentPersistence.save(payment);
		order.completePayment();
		return orderPersistence.saveAndFlush(order);
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("start-payment-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("start-user")));
	}

	private Order saveOrder(Member member, int quantity) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), quantity, UNIT_PRICE));
		return orderPersistence.saveAndFlush(order);
	}
}
