package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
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
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 결과가 정해지지 않은 결제를 운영자에게 알리는 주기를 실제 DB 위에서 확인한다. 통지 시각을 보낸 뒤에
 * 남긴다는 것이 이 배치의 핵심이고, 그 순서는 커밋 경계 위에서만 드러난다.
 *
 * <p>통지 승급 시간은 운영 값(1시간) 그대로 두고, 승인 요청 시각을 과거로 찍거나 시계를 돌려 경계를 만든다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class NotifyPaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final String PG_PAYMENT_KEY = "pg-payment-1";

	@Autowired
	private NotifyPaymentUseCase notifyPaymentUseCase;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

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

	/** 비어 있으면 시계가 실제 시각을 준다 */
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		now.set(null);
		willAnswer(invocation -> {
			LocalDateTime fixed = now.get();
			return fixed == null ? Instant.now() : fixed.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("승급 시간을 넘긴 결제를 알리고 마지막으로 알린 시각을 남긴다")
	@Test
	void notifyStalled_whenThresholdPassed_notifiesAndStampsTime() {
		Payment payment = unknownPayment();

		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).should()
			.notifyManualReviewRequired(any(Long.class), any(String.class), any(String.class));
		assertThat(reload(payment).getLastNotifyAt()).isNotNull();
	}

	@DisplayName("결제창을 연 지 오래됐어도 승인을 요청한 지 1시간이 안 됐으면 알리지 않는다")
	@Test
	void notifyStalled_whenOpenedLongAgoButRequestedWithinAnHour_doesNotNotify() {
		LocalDateTime requestedAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
		Payment payment = unknownPayment(requestedAt);
		paymentPersistence.moveCreatedAt(payment.getId(), requestedAt.minusHours(3));

		now.set(requestedAt.plusMinutes(59));
		notifyPaymentUseCase.notifyStalled();
		// 1시간이 '넘은' 시도만 대상이라 딱 1시간인 시각에도 아직 알리지 않는다.
		now.set(requestedAt.plusHours(1));
		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
		assertThat(reload(payment).getLastNotifyAt()).isNull();
	}

	@DisplayName("승인을 요청한 지 1시간이 넘은 확인 중 시도를 알린다")
	@Test
	void notifyStalled_whenRequestedOverAnHourAgo_notifies() {
		LocalDateTime requestedAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
		Payment payment = unknownPayment(requestedAt);

		now.set(requestedAt.plusHours(1).plusSeconds(1));
		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).should()
			.notifyManualReviewRequired(eq(payment.getOrderId()), eq(payment.getPaymentNumber()), any(String.class));
		assertThat(reload(payment).getLastNotifyAt()).isEqualTo(requestedAt.plusHours(1).plusSeconds(1));
	}

	@DisplayName("통지 간격이 지나기 전에는 다시 알리지 않는다")
	@Test
	void notifyStalled_whenIntervalHasNotPassed_doesNotNotifyAgain() {
		unknownPayment();
		notifyPaymentUseCase.notifyStalled();

		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).should(times(1))
			.notifyManualReviewRequired(any(Long.class), any(String.class), any(String.class));
	}

	@DisplayName("통지 간격이 지나면 상태가 이어지는 동안 다시 알린다")
	@Test
	void notifyStalled_whenIntervalPassed_notifiesAgain() {
		Payment payment = unknownPayment();
		payment.recordNotified(LocalDateTime.now().minusHours(3));
		paymentPersistence.save(payment);

		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).should()
			.notifyManualReviewRequired(any(Long.class), any(String.class), any(String.class));
		assertThat(reload(payment).getLastNotifyAt()).isAfter(LocalDateTime.now().minusMinutes(1));
	}

	@DisplayName("통지 전송이 실패하면 알린 것으로 남기지 않아 다음 주기에 다시 대상이 된다")
	@Test
	void notifyStalled_whenSendingFails_leavesItAsATargetAgain() {
		Payment payment = unknownPayment();
		willThrow(new IllegalStateException("전송 실패"))
			.given(notificationPort).notifyManualReviewRequired(any(Long.class), any(String.class), any(String.class));

		notifyPaymentUseCase.notifyStalled();

		// 먼저 남기고 보내면 한 번도 안 나갔는데 다시 대상이 되지 않는다.
		assertThat(reload(payment).getLastNotifyAt()).isNull();
		notifyPaymentUseCase.notifyStalled();
		then(notificationPort).should(times(2))
			.notifyManualReviewRequired(any(Long.class), any(String.class), any(String.class));
	}

	@DisplayName("종결된 결제는 통지 대상에서 저절로 빠진다")
	@Test
	void notifyStalled_whenPaymentIsSettled_stopsNotifying() {
		Payment payment = unknownPayment();
		payment.failByLookup(PaymentCloseCode.PG_DECLINED,
			PgLookupAnswer.notApprovable(payment.getPaymentNumber(), payment.getAmount(), "승인 가능 시간 초과"), null);
		paymentPersistence.save(payment);

		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
	}

	@DisplayName("확인 중인 상태마다 승인을 요청한 지 1시간이 넘은 시도를 알리고 1시간인 시도는 알리지 않는다")
	@ParameterizedTest
	@MethodSource("pendingStatuses")
	void notifyStalled_whenPendingAttemptRequestedOverAnHourAgo_notifies(PaymentStatus status) {
		LocalDateTime requestedAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
		Payment payment = attemptIn(status, requestedAt);

		now.set(requestedAt.plusHours(1));
		notifyPaymentUseCase.notifyStalled();
		then(notificationPort).shouldHaveNoInteractions();

		now.set(requestedAt.plusHours(1).plusSeconds(1));
		notifyPaymentUseCase.notifyStalled();
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(payment.getOrderId()), eq(payment.getPaymentNumber()), any(String.class));
		assertThat(reload(payment).getLastNotifyAt()).isEqualTo(requestedAt.plusHours(1).plusSeconds(1));
	}

	@DisplayName("승인을 요청한 지 1시간이 넘었어도 확인 중이 아닌 시도는 알리지 않는다")
	@ParameterizedTest
	@MethodSource("notPendingStatuses")
	void notifyStalled_whenAttemptIsNotPending_doesNotNotify(PaymentStatus status) {
		Payment payment = attemptIn(status, LocalDateTime.now().minusHours(2));

		notifyPaymentUseCase.notifyStalled();

		then(notificationPort).shouldHaveNoInteractions();
		assertThat(reload(payment).getLastNotifyAt()).isNull();
	}

	@DisplayName("대상이 한 주기에 집는 수보다 많아도 알린 적 없는 시도를 먼저 알린다")
	@Test
	void notifyStalled_whenTargetsExceedBatch_notifiesNeverNotifiedFirst() {
		LocalDateTime requestedAt = LocalDateTime.now().minusHours(5);
		// 결제 식별자가 클수록 마지막으로 알린 시각이 이르다. 식별자 순으로 집으면 이 100건이 한 주기를 다 채운다.
		List<Payment> notified = new ArrayList<>();
		for (int i = 0; i < NotifyPaymentUseCase.BATCH_SIZE; i++) {
			notified.add(notifiedAttempt(requestedAt, requestedAt.plusHours(2).minusMinutes(i)));
		}
		Payment neverNotified = attemptIn(PaymentStatus.UNKNOWN, requestedAt);

		notifyPaymentUseCase.notifyStalled();

		ArgumentCaptor<String> paymentNumbers = ArgumentCaptor.forClass(String.class);
		then(notificationPort).should(times(NotifyPaymentUseCase.BATCH_SIZE))
			.notifyManualReviewRequired(any(Long.class), paymentNumbers.capture(), any(String.class));
		// 알린 적 있는 시도 중에서는 마지막으로 알린 시각이 가장 늦은 것, 곧 식별자가 가장 작은 것이 밀린다.
		assertThat(paymentNumbers.getAllValues())
			.contains(neverNotified.getPaymentNumber())
			.doesNotContain(notified.get(0).getPaymentNumber());
		assertThat(reload(neverNotified).getLastNotifyAt()).isNotNull();
	}

	private static Stream<PaymentStatus> pendingStatuses() {
		return Arrays.stream(PaymentStatus.values()).filter(PaymentStatus::isPending);
	}

	private static Stream<PaymentStatus> notPendingStatuses() {
		return Arrays.stream(PaymentStatus.values()).filter(status -> !status.isPending());
	}

	private Payment notifiedAttempt(LocalDateTime approvalRequestedAt, LocalDateTime notifiedAt) {
		Payment payment = attemptIn(PaymentStatus.UNKNOWN, approvalRequestedAt);
		payment.recordNotified(notifiedAt);
		return paymentPersistence.save(payment);
	}

	private Payment reload(Payment payment) {
		return paymentPersistence.findById(payment.getId()).orElseThrow();
	}

	/** 승인을 요청한 지 통지 승급 시간이 넘은 확인 중 시도 */
	private Payment unknownPayment() {
		return unknownPayment(LocalDateTime.now().minusHours(2));
	}

	private Payment unknownPayment(LocalDateTime approvalRequestedAt) {
		return attemptIn(PaymentStatus.UNKNOWN, approvalRequestedAt);
	}

	/** 결제 대기와 만료는 승인을 요청하지 않아 승인 요청 시각이 없다 */
	private Payment attemptIn(PaymentStatus status, LocalDateTime approvalRequestedAt) {
		// 받아들이지 않는 전이가 환불을 열 때 결제 식별자가 있어야 해 먼저 저장한다.
		Payment payment = paymentPersistence.save(readyPayment());
		Runnable transition = switch (status) {
			case READY -> () -> {
			};
			case EXPIRED -> () -> payment.expire(PaymentCloseCode.SUPERSEDED);
			case IN_PROGRESS -> () -> payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
			case UNKNOWN -> () -> {
				payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
				payment.markUnknown(false, null);
			};
			case SUCCEEDED -> () -> {
				payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
				payment.succeed(approvalOf(payment, payment.getAmount(), "pg-tx-" + payment.getPaymentNumber()));
			};
			case FAILED -> () -> {
				payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
				payment.decline("카드 한도 초과");
			};
			case REJECTED -> () -> {
				payment.markInProgress(PG_PAYMENT_KEY, approvalRequestedAt);
				payment.reject(PaymentCloseCode.AMOUNT_MISMATCH,
					approvalOf(payment, payment.getAmount() + 1_000, "pg-tx-" + payment.getPaymentNumber()));
			};
		};
		transition.run();
		Payment saved = paymentPersistence.save(payment);
		assertThat(saved.getStatus()).isEqualTo(status);
		return saved;
	}

	private Payment readyPayment() {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("notify-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("notify-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);

		return Payment.start(saved.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PAY-" + uniqueSuffix, "idem-" + uniqueSuffix, saved.getTotalPrice());
	}
}
