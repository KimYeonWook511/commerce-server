package com.commerce.stock.application.usecase.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.common.exception.CustomException;
import com.commerce.common.exception.ErrorCode;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.CreateProductService;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockHistoryPageResult;
import com.commerce.stock.application.dto.StockHistoryResult;
import com.commerce.stock.application.service.AdminStockService;
import com.commerce.stock.application.usecase.ChangeStockUseCase;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 겹친 재고 변경이 하나씩 차례로 처리한 것과 같은 답을 받는지 실제 유스케이스·DB·행 잠금 위에서 확인한다.
 * 앞선 요청을 정한 자리에 세워 두고, 뒤 요청이 끝났거나 잠금을 기다리기 시작한 것을 MySQL의 잠금 대기 정보로 확인한
 * 뒤 앞선 요청을 잇는다. 저장소는 실제 메서드를 부르는 spy로 감싸 세워 두는 데만 쓴다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class ChangeStockUseCaseConcurrencyTest {

	private static final String EARLIER = "stock-earlier-request";
	private static final long WAIT_SECONDS = 10;
	private static final Long OPERATOR_ID = 10L;

	/** 재고 행의 잠금을 기다리는 트랜잭션 수 */
	private static final String STOCK_ROW_WAITERS = """
		select count(distinct w.requesting_engine_transaction_id)
		from performance_schema.data_lock_waits w
		join performance_schema.data_locks l on l.engine_lock_id = w.requesting_engine_lock_id
		where l.object_name = 'tbl_stock'
		""";

	/** 같은 재고 멱등 키를 저장하고 아직 커밋하지 않은 이력을 유일 인덱스에서 기다리는 트랜잭션 수 */
	private static final String HISTORY_KEY_WAITERS = """
		select count(distinct w.requesting_engine_transaction_id)
		from performance_schema.data_lock_waits w
		join performance_schema.data_locks l on l.engine_lock_id = w.requesting_engine_lock_id
		where l.object_name = 'tbl_stock_history' and l.index_name = 'uk_stock_history_operator_idempotency'
		""";

	@Autowired
	private ChangeStockUseCase changeStockUseCase;

	@Autowired
	private AdminStockService adminStockService;

	@Autowired
	private ProductService productService;

	@Autowired
	private CreateProductService createProductService;

	@MockitoSpyBean
	private StockRepository stockRepository;

	@MockitoSpyBean
	private StockHistoryRepository stockHistoryRepository;

	@MockitoSpyBean
	private ProductRepository productRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private final CountDownLatch earlierPaused = new CountDownLatch(1);
	private final CountDownLatch resume = new CountDownLatch(1);
	private final AtomicBoolean pauseUsed = new AtomicBoolean(false);
	private final AtomicBoolean resumedBySignal = new AtomicBoolean(false);

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@AfterEach
	void tearDown() {
		resume.countDown();
		persistenceCleanup.deleteAllInBatch(stockPersistence, productPersistence);
	}

	// ── 같은 재고 멱등 키, 같은 상품 ─────────────────────────────────────────────

	@DisplayName("같은 재고 멱등 키의 같은 입고가 겹치면 모두 같은 바뀐 뒤 재고 수량을 받고 재고는 한 번만 늘며 이력은 하나다")
	@Test
	void change_whenSameInboundOverlaps_appliesOnceAndAnswersSame() throws Exception {
		Long product = product(5);
		StockChangeCommand inbound = change(product, "key", 10, StockChangeReason.INBOUND);

		List<Outcome> outcomes = overlapOnStockRow(inbound, inbound, inbound, inbound);

		assertThat(outcomes).hasSize(4).allSatisfy(outcome -> assertAccepted(outcome, 15));
		assertHistories(product, 15);
	}

	@DisplayName("재고를 0으로 만드는 같은 재고 멱등 키의 폐기가 겹쳐도 모두 0을 받고 재고 부족은 없다")
	@Test
	void change_whenSameDisposalOverlapsToZero_nobodyGetsNotEnough() throws Exception {
		Long product = product(10);
		StockChangeCommand disposal = change(product, "key", -10, StockChangeReason.DISPOSAL);

		List<Outcome> outcomes = overlapOnStockRow(disposal, disposal, disposal, disposal);

		assertThat(outcomes).hasSize(4).allSatisfy(outcome -> assertAccepted(outcome, 0));
		assertHistories(product, 0);
	}

	@DisplayName("같은 재고 멱등 키의 다른 내용이 겹치면 앞 요청만 받아들여지고 뒤 요청은 STOCK_IDEMPOTENCY_KEY_CONFLICT다")
	@Test
	void change_whenDifferentContentOverlapsWithSameKey_laterGetsConflict() throws Exception {
		Long product = product(5);

		List<Outcome> outcomes = overlapOnStockRow(
			change(product, "key", 10, StockChangeReason.INBOUND),
			change(product, "key", 20, StockChangeReason.INBOUND));

		assertAccepted(outcomes.get(0), 15);
		assertRejected(outcomes.get(1), StockErrorCode.STOCK_IDEMPOTENCY_KEY_CONFLICT);
		assertHistories(product, 15);
	}

	@DisplayName("앞의 줄이기가 재고가 모자라 거부되면 같은 재고 멱등 키로 겹친 뒤의 입고는 받아들여진다")
	@Test
	void change_whenEarlierIsRejected_laterWithSameKeyIsAccepted() throws Exception {
		Long product = product(0);

		List<Outcome> outcomes = overlapOnStockRow(
			change(product, "key", -5, StockChangeReason.DISPOSAL),
			change(product, "key", 10, StockChangeReason.INBOUND));

		assertRejected(outcomes.get(0), StockErrorCode.STOCK_NOT_ENOUGH);
		assertAccepted(outcomes.get(1), 10);
		assertHistories(product, 10);
	}

	// ── 같은 재고 멱등 키, 다른 상품 ─────────────────────────────────────────────

	@DisplayName("같은 재고 멱등 키로 다른 상품의 입고가 겹치면 하나만 받아들여지고, 진 쪽은 STOCK_IDEMPOTENCY_KEY_CONFLICT에 재고와 이력이 그대로다")
	@Test
	void change_whenSameKeyOverlapsOnOtherProduct_loserGetsConflict() throws Exception {
		Long shirt = product(5);
		Long pants = product(5);
		willAnswer(pauseEarlierAfterRealCall()).given(stockHistoryRepository).save(any());

		List<Outcome> outcomes = overlap(HISTORY_KEY_WAITERS,
			() -> changedQuantity(change(shirt, "key", 10, StockChangeReason.INBOUND)),
			() -> changedQuantity(change(pants, "key", 10, StockChangeReason.INBOUND)));

		assertAccepted(outcomes.get(0), 15);
		assertRejected(outcomes.get(1), StockErrorCode.STOCK_IDEMPOTENCY_KEY_CONFLICT);
		assertHistories(shirt, 15);
		assertThat(quantity(pants)).isEqualTo(5);
		assertThat(stockPersistence.findHistories(pants)).isEmpty();
	}

	@DisplayName("다른 상품의 줄이기가 재고가 모자라 거부되면 같은 재고 멱등 키로 겹친 입고는 받아들여진다")
	@Test
	void change_whenDecreaseOnOtherProductIsRejected_overlappingInboundIsAccepted() throws Exception {
		Long shirt = product(0);
		Long pants = product(5);
		willAnswer(pauseEarlierAfterRealCall())
			.given(stockHistoryRepository).findByOperatorMemberIdAndIdempotencyKey(any(), any());

		List<Outcome> outcomes = overlap(HISTORY_KEY_WAITERS,
			() -> changedQuantity(change(shirt, "key", -5, StockChangeReason.DISPOSAL)),
			() -> changedQuantity(change(pants, "key", 10, StockChangeReason.INBOUND)));

		assertRejected(outcomes.get(0), StockErrorCode.STOCK_NOT_ENOUGH);
		assertAccepted(outcomes.get(1), 15);
		assertThat(stockPersistence.findHistories(shirt)).isEmpty();
		assertHistories(pants, 15);
	}

	// ── 다른 재고 멱등 키 ─────────────────────────────────────────────

	@DisplayName("서로 다른 재고 멱등 키의 입고 둘이 겹치면 모두 반영되고 이력의 바뀐 뒤 재고 수량이 차례로 이어진다")
	@Test
	void change_whenInboundsOverlap_appliesBothInOrder() throws Exception {
		Long product = product(5);

		List<Outcome> outcomes = overlapOnStockRow(
			change(product, "first", 10, StockChangeReason.INBOUND),
			change(product, "second", 10, StockChangeReason.INBOUND));

		assertAccepted(outcomes.get(0), 15);
		assertAccepted(outcomes.get(1), 25);
		assertHistories(product, 25, 15);
	}

	@DisplayName("한 번도 재고를 바꾸지 않은 상품에 입고 둘이 겹쳐도 모두 받아들여진다")
	@Test
	void change_whenInboundsOverlapOnNeverChangedProduct_appliesBoth() throws Exception {
		Long product = product(0);

		List<Outcome> outcomes = overlapOnStockRow(
			change(product, "first", 3, StockChangeReason.INBOUND),
			change(product, "second", 4, StockChangeReason.INBOUND));

		assertAccepted(outcomes.get(0), 3);
		assertAccepted(outcomes.get(1), 7);
		assertHistories(product, 7, 3);
	}

	// ── 상품 삭제와 겹칠 때 ─────────────────────────────────────────────

	@DisplayName("입고가 상품을 보기 전에 삭제가 커밋되면 삭제는 성공하고 입고는 PRODUCT_NOT_FOUND이며 재고와 이력이 그대로다")
	@Test
	void change_whenDeleteCommitsBeforeProductRead_getsNotFound() throws Exception {
		Long product = product(5);
		willAnswer(pauseEarlierAfterRealCall()).given(stockRepository).findByProductIdWithPessimisticLock(any());

		List<Outcome> outcomes = overlapWithDelete(product);

		assertRejected(outcomes.get(0), ProductErrorCode.PRODUCT_NOT_FOUND);
		assertThat(outcomes.get(1).error()).isNull();
		assertDeleted(product);
		assertThat(quantity(product)).isEqualTo(5);
		assertThat(stockPersistence.findHistories(product)).isEmpty();
	}

	@DisplayName("입고가 상품을 본 뒤에 삭제가 커밋되면 둘 다 성공하고 입고가 재고와 이력에 남는다")
	@Test
	void change_whenDeleteCommitsAfterProductRead_isApplied() throws Exception {
		Long product = product(5);
		willAnswer(pauseEarlierAfterRealCall()).given(productRepository).findNotDeletedProduct(any());

		List<Outcome> outcomes = overlapWithDelete(product);

		assertAccepted(outcomes.get(0), 15);
		assertThat(outcomes.get(1).error()).isNull();
		assertDeleted(product);
		assertHistories(product, 15);
	}

	// ── 이력을 읽는 동안의 변경 ─────────────────────────────────────────────

	@DisplayName("전체 이력 수를 센 뒤 새 변경이 커밋돼도 한 응답의 전체 이력 수와 줄은 같은 때의 것이다")
	@Test
	void getHistories_whenChangeCommitsWhileReading_returnsOneSnapshot() throws Exception {
		Long product = product(0);
		changeStockUseCase.change(change(product, "before", 10, StockChangeReason.INBOUND));
		willAnswer(pauseEarlierAfterRealCall()).given(stockHistoryRepository).countByProductId(any());

		List<Outcome> outcomes = overlap(STOCK_ROW_WAITERS,
			() -> adminStockService.getHistories(product, BigInteger.ONE),
			() -> changedQuantity(change(product, "while-reading", 5, StockChangeReason.INBOUND)));

		assertAccepted(outcomes.get(1), 15);
		assertThat(outcomes.get(0).error()).isNull();
		StockHistoryPageResult page = (StockHistoryPageResult)outcomes.get(0).value();
		assertThat(page.totalCount()).isEqualTo(1);
		assertThat(page.histories()).extracting(StockHistoryResult::stockQuantity).containsExactly(10);
		assertHistories(product, 15, 10);
	}

	// ── 순서 통제 ─────────────────────────────────────────────

	/** 앞선 요청을 재고 행을 잠근 직후 세우고, 나머지가 모두 그 잠금을 기다리는 것을 본 뒤 잇는다 */
	private List<Outcome> overlapOnStockRow(StockChangeCommand earlier, StockChangeCommand... laters) throws Exception {
		willAnswer(pauseEarlierAfterRealCall()).given(stockRepository).findByProductIdWithPessimisticLock(any());

		List<Callable<Object>> requests = Arrays.stream(laters)
			.<Callable<Object>>map(later -> () -> changedQuantity(later))
			.toList();
		return overlap(STOCK_ROW_WAITERS, () -> changedQuantity(earlier), requests);
	}

	private List<Outcome> overlapWithDelete(Long productId) throws Exception {
		return overlap(STOCK_ROW_WAITERS,
			() -> changedQuantity(change(productId, "key", 10, StockChangeReason.INBOUND)),
			() -> {
				productService.deleteProduct(productId);
				return null;
			});
	}

	private List<Outcome> overlap(String waitersQuery, Callable<Object> earlier, Callable<Object> later)
		throws Exception {
		return overlap(waitersQuery, earlier, List.of(later));
	}

	/**
	 * 앞선 요청이 정한 자리에 선 뒤 나머지를 보낸다. 나머지가 끝났거나 잠금을 기다리는 것이 모두 보이면 앞선 요청을
	 * 잇고, 앞선 요청부터 순서대로 결과를 돌려준다.
	 */
	private List<Outcome> overlap(String waitersQuery, Callable<Object> earlier, List<Callable<Object>> laters)
		throws Exception {
		FutureTask<Outcome> earlierRequest = start(EARLIER, earlier);
		assertThat(earlierPaused.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("앞선 요청이 정한 자리에 서지 못했다").isTrue();

		List<FutureTask<Outcome>> requests = new ArrayList<>(List.of(earlierRequest));
		for (Callable<Object> later : laters) {
			requests.add(start("stock-later-request", later));
		}
		try (Connection root = TestcontainersSupport.openMySqlRootConnection()) {
			await("뒤 요청이 모두 끝나거나 잠금을 기다리기 시작한다")
				.atMost(Duration.ofSeconds(WAIT_SECONDS))
				.pollInterval(Duration.ofMillis(50))
				.until(() -> requests.stream().skip(1).filter(FutureTask::isDone).count()
					+ count(root, waitersQuery) >= laters.size());
		}
		resume.countDown();

		List<Outcome> outcomes = new ArrayList<>();
		for (FutureTask<Outcome> request : requests) {
			outcomes.add(request.get(WAIT_SECONDS, TimeUnit.SECONDS));
		}
		assertThat(resumedBySignal).as("앞선 요청이 신호를 받기 전에 대기 시간이 지났다").isTrue();
		return outcomes;
	}

	private Answer<Object> pauseEarlierAfterRealCall() {
		return invocation -> {
			Object result = invocation.callRealMethod();
			if (Thread.currentThread().getName().equals(EARLIER) && pauseUsed.compareAndSet(false, true)) {
				earlierPaused.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		};
	}

	private static FutureTask<Outcome> start(String threadName, Callable<Object> request) {
		FutureTask<Outcome> task = new FutureTask<>(() -> {
			try {
				return new Outcome(request.call(), null);
			} catch (Throwable ex) {
				return new Outcome(null, ex);
			}
		});
		new Thread(task, threadName).start();
		return task;
	}

	private static long count(Connection connection, String query) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(query)) {
			resultSet.next();
			return resultSet.getLong(1);
		}
	}

	private record Outcome(Object value, Throwable error) {
	}

	// ── 확인 ─────────────────────────────────────────────

	private static void assertAccepted(Outcome outcome, int stockQuantity) {
		assertThat(outcome.error()).isNull();
		assertThat(outcome.value()).isEqualTo(stockQuantity);
	}

	private static void assertRejected(Outcome outcome, ErrorCode errorCode) {
		assertThat(outcome.error()).isInstanceOfSatisfying(CustomException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(errorCode));
	}

	/** 최신순 이력의 바뀐 뒤 재고 수량과, 맨 위 줄이 지금 재고 수량인지 본다 */
	private void assertHistories(Long productId, Integer... stockQuantities) {
		assertThat(stockPersistence.findHistories(productId)).extracting(StockHistory::getStockQuantity)
			.containsExactly(stockQuantities);
		assertThat(quantity(productId)).isEqualTo(stockQuantities[0]);
	}

	private void assertDeleted(Long productId) {
		assertThat(productPersistence.findById(productId).map(Product::getDeletedAt)).isPresent();
	}

	private int quantity(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	// ── 준비 ─────────────────────────────────────────────

	/** 상품을 등록하고, 처음 재고는 이력을 남기지 않고 넣는다 */
	private Long product(int stockQuantity) {
		Long productId = createProductService.createProduct(ProductWriteCommand.builder()
			.name("product").price(10_000).status(ProductStatus.ON_SALE).build()).getProductId();
		if (stockQuantity > 0) {
			stockPersistence.changeQuantity(productId, stockQuantity);
		}
		return productId;
	}

	private int changedQuantity(StockChangeCommand command) {
		return changeStockUseCase.change(command).stockQuantity();
	}

	private static StockChangeCommand change(Long productId, String key, int quantityChange, StockChangeReason reason) {
		return StockChangeCommand.builder()
			.operatorMemberId(OPERATOR_ID)
			.idempotencyKey(key)
			.productId(productId)
			.quantityChange(quantityChange)
			.reason(reason)
			.build();
	}
}
