package com.commerce.outbox.stock.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.outbox.domain.repository.ProcessedEventRepository;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.outbox.stock.application.dto.StockRestoreConsumeCommand;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxConsumeService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 같은 재고 복구 메시지가 두 번 또는 동시에 소비돼도 재고가 품목마다 한 번만 늘고 이력이 하나씩만 남는지 실제 DB
 * 위에서 확인한다.
 * 중복은 처리 기록의 사전 확인과 유일 인덱스가 막으므로, 처리 기록 저장소나 소비 서비스를 대역으로 바꾸면 그 무대가
 * 사라진다. 저장소는 실제 메서드를 부르는 spy로 감싸 확인 시점에 소비를 세워 두는 데만 쓴다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	OutboxPersistenceTestSupport.class,
	StockPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class
})
class StockRestoreOutboxConsumeServiceConcurrencyTest {

	private static final String EVENT_ID = "01ARZ3NDEKTSV4RRFFQ69G5FAV";
	private static final Long ORDER_ID = 77L;
	private static final int INITIAL_QUANTITY = 10;
	private static final int FIRST_ITEM_QUANTITY = 2;
	private static final int SECOND_ITEM_QUANTITY = 3;

	/** 순서를 통제할 소비를 이 접두어의 스레드로 돌려, spy가 그 소비만 세워 두게 한다 */
	private static final String PAUSED_CONSUMER = "stock-restore-paused-consumer-";

	private static final long WAIT_SECONDS = 10;

	@Autowired
	private StockRestoreOutboxConsumeService consumeService;

	/** 소비가 처리 기록을 확인하는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private ProcessedEventRepository processedEventRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	private Long firstProductId;
	private Long secondProductId;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@BeforeEach
	void setUp() {
		firstProductId = saveProductWithStock("first");
		secondProductId = saveProductWithStock("second");
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(outboxPersistence, stockPersistence, productPersistence);
	}

	@DisplayName("같은 재고 복구 메시지를 차례로 두 번 소비하면 두 번째는 처리 기록을 보고 건너뛰어 재고가 품목마다 한 번만 는다")
	@Test
	void consume_whenSameEventConsumedTwice_restoresStockOnce() {
		// given
		StockRestoreConsumeCommand command = command();

		// when
		consumeService.consume(command);
		consumeService.consume(command);

		// then
		assertRestoredOnce();
	}

	@DisplayName("늦은 소비가 처리 기록을 확인하기 전에 앞선 소비가 커밋하면 늦은 쪽은 처리 기록을 보고 건너뛰어 재고가 한 번만 는다")
	@Test
	void consume_whenLateConsumerChecksAfterEarlierCommit_skipsAndRestoresOnce() throws InterruptedException {
		// given
		StockRestoreConsumeCommand command = command();
		CountDownLatch reached = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		willAnswer(invocation -> {
			if (isPausedConsumer() && reached.getCount() > 0) {
				reached.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return invocation.callRealMethod();
		}).given(processedEventRepository).existsByEventIdAndConsumerType(any(), any());

		AtomicReference<Throwable> lateError = new AtomicReference<>();
		Thread late = new Thread(() -> {
			try {
				consumeService.consume(command);
			} catch (Throwable ex) {
				lateError.set(ex);
			}
		}, PAUSED_CONSUMER + "late");

		// when
		late.start();
		assertThat(reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		consumeService.consume(command);
		resume.countDown();
		late.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

		// then
		assertThat(resumedBySignal).isTrue();
		assertThat(lateError.get()).isNull();
		assertRestoredOnce();
	}

	@DisplayName("두 소비가 모두 처리 기록이 없다고 확인한 뒤 저장하면 늦은 쪽은 유일 인덱스에 막혀 실패하고 재고는 한 번만 늘며, 다시 소비해도 건너뛴다")
	@Test
	void consume_whenBothConsumersCheckBeforeSave_lateOneBlockedByUniqueIndex() throws InterruptedException {
		// given
		StockRestoreConsumeCommand command = command();
		int consumers = 2;
		CountDownLatch checked = new CountDownLatch(consumers);
		CountDownLatch resume = new CountDownLatch(1);
		ConcurrentLinkedQueue<Boolean> checkResults = new ConcurrentLinkedQueue<>();
		willAnswer(invocation -> callRealThenWaitForResume(invocation, checked, resume, checkResults))
			.given(processedEventRepository).existsByEventIdAndConsumerType(any(), any());

		ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
		List<Thread> threads = new ArrayList<>();
		for (int i = 0; i < consumers; i++) {
			threads.add(new Thread(() -> {
				try {
					consumeService.consume(command);
				} catch (Throwable ex) {
					errors.add(ex);
				}
			}, PAUSED_CONSUMER + i));
		}

		// when
		threads.forEach(Thread::start);
		assertThat(checked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		resume.countDown();
		for (Thread thread : threads) {
			thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		}

		// then
		assertThat(checkResults).containsExactly(false, false);
		assertThat(errors).singleElement().isInstanceOf(DataIntegrityViolationException.class);
		assertRestoredOnce();

		// 실패한 소비가 다시 시도되면 앞선 처리 기록을 보고 건너뛴다.
		consumeService.consume(command);
		assertRestoredOnce();
	}

	// ── 순서 통제 ──

	/** 처리 기록 확인을 실제로 부른 뒤, 세워 둘 소비가 모두 확인을 마칠 때까지 저장 앞에서 기다린다 */
	private static Object callRealThenWaitForResume(InvocationOnMock invocation, CountDownLatch checked,
		CountDownLatch resume, ConcurrentLinkedQueue<Boolean> checkResults) throws Throwable {
		Object result = invocation.callRealMethod();
		if (isPausedConsumer()) {
			checkResults.add((Boolean)result);
			checked.countDown();
			resume.await(WAIT_SECONDS, TimeUnit.SECONDS);
		}
		return result;
	}

	private static boolean isPausedConsumer() {
		return Thread.currentThread().getName().startsWith(PAUSED_CONSUMER);
	}

	// ── 헬퍼 ──

	private StockRestoreConsumeCommand command() {
		return StockRestoreConsumeCommand.builder()
			.eventId(EVENT_ID)
			.orderId(ORDER_ID)
			.items(List.of(
				StockRestoreConsumeCommand.Item.builder().productId(firstProductId).quantity(FIRST_ITEM_QUANTITY).build(),
				StockRestoreConsumeCommand.Item.builder().productId(secondProductId).quantity(SECOND_ITEM_QUANTITY).build()
			))
			.build();
	}

	private void assertRestoredOnce() {
		assertThat(stockQuantity(firstProductId)).isEqualTo(INITIAL_QUANTITY + FIRST_ITEM_QUANTITY);
		assertThat(stockQuantity(secondProductId)).isEqualTo(INITIAL_QUANTITY + SECOND_ITEM_QUANTITY);
		assertSingleHistory(firstProductId, FIRST_ITEM_QUANTITY);
		assertSingleHistory(secondProductId, SECOND_ITEM_QUANTITY);
		assertThat(outboxPersistence.countProcessedEvents()).isEqualTo(1L);
	}

	private void assertSingleHistory(Long productId, int restoredQuantity) {
		assertThat(stockPersistence.findHistories(productId)).singleElement().satisfies(history -> {
			assertThat(history.getReason()).isEqualTo(StockChangeReason.ORDER_EXPIRED);
			assertThat(history.getOrderId()).isEqualTo(ORDER_ID);
			assertThat(history.getQuantityChange()).isEqualTo(restoredQuantity);
			assertThat(history.getStockQuantity()).isEqualTo(INITIAL_QUANTITY + restoredQuantity);
		});
	}

	private int stockQuantity(Long productId) {
		return stockPersistence.findByProductId(productId).map(Stock::getQuantity).orElseThrow();
	}

	private Long saveProductWithStock(String name) {
		Product product = productPersistence.save(Product.create(name, 1000, null, null, ProductStatus.ON_SALE));
		stockPersistence.save(Stock.create(product.getId(), INITIAL_QUANTITY));
		return product.getId();
	}
}
