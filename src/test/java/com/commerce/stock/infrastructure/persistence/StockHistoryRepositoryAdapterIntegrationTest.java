package com.commerce.stock.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.DuplicateStockIdempotencyKeyException;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.support.TestcontainersSupport;

/**
 * 재고 멱등 키의 유일 제약을 실제 DB로 확인한다. 테스트마다 커밋하지 않고 롤백하므로, 여기서 드러나는 위반은 커밋이
 * 아니라 저장할 때 난 것이다.
 */
@Tag("docker")
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaConfig.class, StockHistoryRepositoryAdapter.class})
class StockHistoryRepositoryAdapterIntegrationTest {

	private static final Long OPERATOR_ID = 9_000L;

	@Autowired
	private StockHistoryRepository stockHistoryRepository;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@DisplayName("같은 운영자의 같은 재고 멱등 키로 다른 상품의 이력을 저장하면 저장할 때 도메인 예외로 옮겨진다")
	@Test
	void save_whenSameOperatorReusesKey_throwsDuplicateExceptionBeforeCommit() {
		stockHistoryRepository.save(inbound(1L, OPERATOR_ID, "key"));

		assertThatThrownBy(() -> stockHistoryRepository.save(inbound(2L, OPERATOR_ID, "key")))
			.isInstanceOf(DuplicateStockIdempotencyKeyException.class);
	}

	@DisplayName("운영자가 다르거나 재고 멱등 키의 대소문자가 다르면 각각 저장되고 자기 이력을 찾는다")
	@Test
	void save_whenOperatorOrKeyCaseDiffers_savesEach() {
		StockHistory lower = stockHistoryRepository.save(inbound(1L, OPERATOR_ID, "key"));
		StockHistory upper = stockHistoryRepository.save(inbound(1L, OPERATOR_ID, "KEY"));
		StockHistory other = stockHistoryRepository.save(inbound(1L, OPERATOR_ID + 1, "key"));

		assertThat(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, "key")).contains(lower);
		assertThat(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, "KEY")).contains(upper);
		assertThat(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID + 1, "key"))
			.contains(other);
	}

	@DisplayName("재고 멱등 키가 없는 주문의 이력은 몇 줄이든 저장된다")
	@Test
	void save_whenOrderHistoriesHaveNoKey_savesAll() {
		stockHistoryRepository.save(StockHistory.byOrder(1L, -1, 4, StockChangeReason.ORDER_CREATED, 100L));
		stockHistoryRepository.save(StockHistory.byOrder(1L, 1, 5, StockChangeReason.ORDER_CANCELED, 100L));

		assertThat(stockHistoryRepository.countByProductId(1L)).isEqualTo(2);
	}

	@DisplayName("다른 무결성 위반은 도메인 예외로 바꾸지 않고 그대로 올린다")
	@Test
	void save_whenOtherIntegrityViolation_propagatesAsIs() {
		StockHistory history = inbound(1L, OPERATOR_ID, "key");
		ReflectionTestUtils.setField(history, "productId", null);

		assertThatThrownBy(() -> stockHistoryRepository.save(history))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	private static StockHistory inbound(Long productId, Long operatorMemberId, String idempotencyKey) {
		return StockHistory.byOperator(
			productId, 1, 1, StockChangeReason.INBOUND, null, operatorMemberId, idempotencyKey);
	}
}
