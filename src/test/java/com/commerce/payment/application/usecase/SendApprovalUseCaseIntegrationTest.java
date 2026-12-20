package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.undetermined;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 확인 중인 시도에 온 승인 답이 앞선 답의 유무나 그 사이 바뀐 상태에 따라 실제 DB에 어떻게 남는지 본다.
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
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class SendApprovalUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;

	@Autowired
	private SendApprovalUseCase sendApprovalUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private PaymentService paymentService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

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
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway gateway;

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("확인 중인 시도의 승인이 분명하게 거절되면 그 문구를 거절 사유로 담아 실패로 끝나고 같은 주문에 새 결제를 시작할 수 있다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflect_whenDeclined_failsAndFreesOrder(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);
		gateway.answerApproval(declined("카드사에서 거절했습니다"));

		sendApprovalUseCase.reflect(send(attempt));

		Payment failed = reload(attempt);
		assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(failed.getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
		assertThat(failed.getFailureReason()).isEqualTo("카드사에서 거절했습니다");
		assertThat(start(attempt.getMemberId(), attempt.getOrderId())).isNotEqualTo(attempt.getPaymentNumber());
	}

	@DisplayName("확인 중인 시도의 승인 답으로 결과를 판단할 수 없으면 결과 불명이고, 이유 없는 거절 여부와 거절 사유는 마지막 답의 값이라 문구가 없으면 비어 있다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflect_whenUndetermined_keepsLastAnswer(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);

		gateway.answerApproval(undetermined(true, true, "마지막 답의 문구"));
		sendApprovalUseCase.reflect(send(attempt));

		Payment withReason = reload(attempt);
		assertThat(withReason.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(withReason.isRejectedWithoutReason()).isTrue();
		assertThat(withReason.getFailureReason()).isEqualTo("마지막 답의 문구");

		gateway.answerApproval(undetermined(true, false, null));
		sendApprovalUseCase.reflect(send(attempt));

		Payment withoutReason = reload(attempt);
		assertThat(withoutReason.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(withoutReason.isRejectedWithoutReason()).isFalse();
		assertThat(withoutReason.getFailureReason()).isNull();
	}

	@DisplayName("승인 답을 기다리는 동안 실패로 끝난 시도에 승인이 성립하면 받아들이지 않음이 되고 승인 금액 전부의 환불이 하나 접수되며 주문은 결제 완료가 되지 않는다")
	@Test
	void reflect_whenApprovedAfterAttemptFailed_rejectsAndOpensRefund() {
		Payment attempt = pendingAttempt(PaymentStatus.UNKNOWN);
		SendApprovalUseCase.Sent sent = send(attempt);
		paymentService.decline(attempt.getId(), "한도 초과");
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.FAILED);

		sendApprovalUseCase.reflect(sent);

		Payment rejected = reload(attempt);
		assertThat(rejected.getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(rejected.getApprovedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(refundPersistence.findAll()).singleElement().satisfies(refund -> {
			assertThat(refund.getPaymentId()).isEqualTo(attempt.getId());
			assertThat(refund.getAmount()).isEqualTo(UNIT_PRICE);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		});
		assertThat(orderPersistence.getOrderStatusById(attempt.getOrderId())).isEqualTo(OrderStatus.INIT);
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private SendApprovalUseCase.Sent send(Payment attempt) {
		return sendApprovalUseCase.send(attempt, attempt.getAmount(), PgCallSource.BATCH).orElseThrow();
	}

	private Payment reload(Payment attempt) {
		return paymentPersistence.findById(attempt.getId()).orElseThrow();
	}

	/** 승인을 요청해 확인 중이 된 시도. 결과 불명이면 첫 승인의 답이 담겨 있다 */
	private Payment pendingAttempt(PaymentStatus status) {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("send-approval-" + uniqueSuffix.incrementAndGet() + "@example.com"), "password123", MemberUsername.from("send-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Long orderId = orderPersistence.saveAndFlush(order).getId();
		Long paymentId = paymentPersistence.findByPaymentNumber(start(member.getId(), orderId)).orElseThrow().getId();
		paymentService.markInProgress(paymentId, "pg-key-" + uniqueSuffix.incrementAndGet(), LocalDateTime.now());
		if (status == PaymentStatus.UNKNOWN) {
			paymentService.markUnknown(paymentId, true, "첫 답의 문구");
		}
		Payment attempt = paymentPersistence.findById(paymentId).orElseThrow();
		assertThat(attempt.getStatus()).isEqualTo(status);
		return attempt;
	}

	private String start(Long memberId, Long orderId) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			memberId, orderId, PaymentPg.TOSSPAYMENTS, "idem-" + uniqueSuffix.incrementAndGet())).paymentNumber();
	}
}
