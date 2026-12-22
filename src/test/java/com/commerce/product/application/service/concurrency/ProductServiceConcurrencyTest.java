package com.commerce.product.application.service.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.willAnswer;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 같은 상품의 수정·삭제가 겹쳐도 결과가 하나로 정해지는지 실제 서비스·DB·행 잠금 위에서 확인한다.
 * 앞선 요청을 상품을 잠가 읽은 직후 세워 두고, 뒤 요청이 끝났거나 그 행의 잠금을 기다리기 시작한 것을 MySQL의
 * 잠금 대기 정보로 확인한 뒤 앞선 요청을 잇는다. 잠금이 빠지면 뒤 요청이 먼저 끝나 결과가 틀리게 된다.
 * 저장소는 실제 메서드를 부르는 spy로 감싸 읽은 시점에 세워 두는 데만 쓴다.
 */
@Tag("concurrency")
@Tag("docker")
@SpringBootTest
@ActiveProfiles("test")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class
})
class ProductServiceConcurrencyTest {

	private static final String EARLIER = "product-earlier-request";
	private static final String LATER = "product-later-request";
	private static final long WAIT_SECONDS = 10;

	/** 상품 행의 잠금을 기다리는 요청. 기본 키 잠금의 lock_data는 상품 번호다 */
	private static final String PRODUCT_LOCK_WAITS = """
		select count(*)
		from performance_schema.data_lock_waits w
		join performance_schema.data_locks l on l.engine_lock_id = w.requesting_engine_lock_id
		where l.object_name = 'tbl_product' and l.index_name = 'PRIMARY' and l.lock_data = ?
		""";

	@Autowired
	private ProductService productService;

	/** 수정·삭제가 상품을 잠가 읽는 시점을 잡으려고 감싼다 */
	@MockitoSpyBean
	private ProductRepository productRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	private Long productId;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@BeforeEach
	void setUp() {
		productId = productPersistence.save(Product.create(
			"original", 10_000, "original description", "https://example.com/original.png", ProductStatus.ON_SALE
		)).getId();
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(productPersistence);
	}

	@DisplayName("수정 두 개가 겹치면 뒤 수정의 값이 모두 남고 두 수정의 값이 섞이지 않는다")
	@Test
	void updateProduct_whenUpdateOverlapsUpdate_keepsAllValuesOfLaterUpdate() throws Exception {
		// given
		ProductWriteCommand first = command("first", 20_000, "first description",
			"https://example.com/first.png", ProductStatus.STOPPED);
		ProductWriteCommand second = command("second", 30_000, "second description",
			"https://example.com/second.png", ProductStatus.SOLD_OUT);

		// when
		Overlap overlap = overlap(
			() -> productService.updateProduct(productId, first),
			() -> productService.updateProduct(productId, second)
		);

		// then
		assertThat(overlap.earlierError()).isNull();
		assertThat(overlap.laterError()).isNull();
		Product product = productPersistence.findById(productId).orElseThrow();
		assertThat(product.getName()).isEqualTo("second");
		assertThat(product.getPrice()).isEqualTo(30_000);
		assertThat(product.getDescription()).isEqualTo("second description");
		assertThat(product.getImageUrl()).isEqualTo("https://example.com/second.png");
		assertThat(product.getStatus()).isEqualTo(ProductStatus.SOLD_OUT);
		assertThat(product.getDeletedAt()).isNull();
	}

	@DisplayName("삭제가 먼저 처리되면 겹친 수정은 PRODUCT_NOT_FOUND를 받고 상품은 삭제된 채다")
	@Test
	void updateProduct_whenDeleteReadsFirst_throwsNotFoundAndProductStaysDeleted() throws Exception {
		// when
		Overlap overlap = overlap(
			() -> productService.deleteProduct(productId),
			() -> productService.updateProduct(productId, command("updated", 20_000, null, null, ProductStatus.ON_SALE))
		);

		// then
		assertThat(overlap.earlierError()).isNull();
		assertProductNotFound(overlap.laterError());
		Product product = productPersistence.findById(productId).orElseThrow();
		assertThat(product.getDeletedAt()).isNotNull();
		assertThat(product.getName()).isEqualTo("original");
	}

	@DisplayName("수정이 상품을 읽은 직후 멈춘 동안 삭제를 보내도 둘 다 성공하고, 상품은 삭제된 채 구매자 목록·상세에 다시 보이지 않는다")
	@Test
	void deleteProduct_whenUpdateReadsFirst_bothSucceedAndProductStaysDeleted() throws Exception {
		// when
		Overlap overlap = overlap(
			() -> productService.updateProduct(productId, command("updated", 20_000, null, null, ProductStatus.ON_SALE)),
			() -> productService.deleteProduct(productId)
		);

		// then
		assertThat(overlap.earlierError()).isNull();
		assertThat(overlap.laterError()).isNull();
		assertThat(productPersistence.findById(productId).map(Product::getDeletedAt)).isPresent();
		ProductListQuery firstPage = ProductListQuery.builder().sort(ProductSort.LATEST).page(BigInteger.ONE).build();
		assertThat(productService.getProducts(firstPage).getProducts()).extracting(ProductSummaryResult::getProductId)
			.doesNotContain(productId);
		assertThatThrownBy(() -> productService.getProduct(productId))
			.satisfies(ProductServiceConcurrencyTest::assertProductNotFound);
	}

	@DisplayName("삭제 두 개가 겹치면 앞선 삭제는 성공하고 뒤 삭제는 PRODUCT_NOT_FOUND를 받는다")
	@Test
	void deleteProduct_whenDeleteOverlapsDelete_laterThrowsNotFound() throws Exception {
		// when
		Overlap overlap = overlap(
			() -> productService.deleteProduct(productId),
			() -> productService.deleteProduct(productId)
		);

		// then
		assertThat(overlap.earlierError()).isNull();
		assertProductNotFound(overlap.laterError());
		assertThat(productPersistence.findById(productId).map(Product::getDeletedAt)).isPresent();
	}

	// ── 순서 통제 ──

	/**
	 * 앞선 요청이 상품을 잠가 읽은 직후 세워 두고 뒤 요청을 보낸다. 뒤 요청이 끝났거나 상품 행의 잠금을 기다리는 것이
	 * 보이면 앞선 요청을 잇고, 두 요청이 끝난 뒤 각자의 예외를 돌려준다.
	 */
	private Overlap overlap(Runnable earlier, Runnable later) throws Exception {
		CountDownLatch earlierRead = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);
		AtomicBoolean resumedBySignal = new AtomicBoolean(false);
		willAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (Thread.currentThread().getName().equals(EARLIER)) {
				earlierRead.countDown();
				resumedBySignal.set(resume.await(WAIT_SECONDS, TimeUnit.SECONDS));
			}
			return result;
		}).given(productRepository).findNotDeletedByIdForUpdate(productId);

		RequestThread earlierRequest = RequestThread.start(EARLIER, earlier);
		assertThat(earlierRead.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("앞선 요청이 상품을 읽지 못했다").isTrue();

		RequestThread laterRequest = RequestThread.start(LATER, later);
		try (Connection root = TestcontainersSupport.openMySqlRootConnection()) {
			await("뒤 요청이 끝나거나 상품 행의 잠금을 기다리기 시작한다")
				.atMost(Duration.ofSeconds(WAIT_SECONDS))
				.pollInterval(Duration.ofMillis(50))
				.until(() -> laterRequest.isFinished() || isWaitingForProductLock(root));
		}
		resume.countDown();

		earlierRequest.join();
		laterRequest.join();
		assertThat(resumedBySignal).as("앞선 요청이 신호를 받기 전에 대기 시간이 지났다").isTrue();
		return new Overlap(earlierRequest.error(), laterRequest.error());
	}

	private boolean isWaitingForProductLock(Connection root) throws SQLException {
		try (PreparedStatement statement = root.prepareStatement(PRODUCT_LOCK_WAITS)) {
			statement.setString(1, String.valueOf(productId));
			try (ResultSet resultSet = statement.executeQuery()) {
				return resultSet.next() && resultSet.getLong(1) > 0;
			}
		}
	}

	private record Overlap(Throwable earlierError, Throwable laterError) {
	}

	private static final class RequestThread {

		private final Thread thread;
		private final AtomicReference<Throwable> error = new AtomicReference<>();
		private final AtomicBoolean finished = new AtomicBoolean(false);

		private RequestThread(String name, Runnable request) {
			this.thread = new Thread(() -> {
				try {
					request.run();
				} catch (Throwable ex) {
					error.set(ex);
				} finally {
					finished.set(true);
				}
			}, name);
		}

		static RequestThread start(String name, Runnable request) {
			RequestThread requestThread = new RequestThread(name, request);
			requestThread.thread.start();
			return requestThread;
		}

		boolean isFinished() {
			return finished.get();
		}

		Throwable error() {
			return error.get();
		}

		void join() throws InterruptedException {
			thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
			assertThat(thread.isAlive()).as(thread.getName() + "이 끝나지 않았다").isFalse();
		}
	}

	// ── 헬퍼 ──

	private static void assertProductNotFound(Throwable error) {
		assertThat(error).isInstanceOf(ProductException.class);
		assertThat(((ProductException)error).getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND);
	}

	private static ProductWriteCommand command(String name, int price, String description, String imageUrl,
		ProductStatus status) {
		return ProductWriteCommand.builder()
			.name(name)
			.price(price)
			.description(description)
			.imageUrl(imageUrl)
			.status(status)
			.build();
	}
}
