package com.commerce.stock.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.infrastructure.persistence.StockHistoryRepositoryAdapter;

@DataJpaTest
@Import({JpaConfig.class, StockHistoryRepositoryAdapter.class})
@ActiveProfiles("test")
class StockHistoryRepositoryJpaAdapterTest {

	private static final Long PRODUCT_ID = 1L;
	private static final Long OTHER_PRODUCT_ID = 2L;
	private static final Long OPERATOR_ID = 10L;

	@Autowired
	private StockHistoryRepository stockHistoryRepository;

	@DisplayName("상품의 이력 개수와 한 페이지는 다른 상품의 이력을 빼고 나중에 저장한 것부터 준다")
	@Test
	void findPageByProductId_whenOtherProductHasHistories_returnsOwnLatestFirst() {
		// given
		List<Long> ids = IntStream.rangeClosed(1, 5)
			.mapToObj(i -> stockHistoryRepository.save(inbound(PRODUCT_ID, OPERATOR_ID, "key-" + i)).getId())
			.toList();
		stockHistoryRepository.save(inbound(OTHER_PRODUCT_ID, OPERATOR_ID, "other"));

		// when & then
		assertThat(stockHistoryRepository.countByProductId(PRODUCT_ID)).isEqualTo(5);
		assertThat(stockHistoryRepository.findPageByProductId(PRODUCT_ID, 0, 2)).extracting(StockHistory::getId)
			.containsExactly(ids.get(4), ids.get(3));
		assertThat(stockHistoryRepository.findPageByProductId(PRODUCT_ID, 4, 2)).extracting(StockHistory::getId)
			.containsExactly(ids.get(0));
	}

	@DisplayName("재고 멱등 키로는 그 운영자의 이력만 찾는다")
	@Test
	void findByOperatorMemberIdAndIdempotencyKey_whenOtherOperatorHasSameKey_returnsOwnHistory() {
		// given
		StockHistory own = stockHistoryRepository.save(inbound(PRODUCT_ID, OPERATOR_ID, "key"));
		stockHistoryRepository.save(inbound(PRODUCT_ID, 11L, "key"));

		// when & then
		assertThat(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, "key"))
			.map(StockHistory::getId).contains(own.getId());
		assertThat(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, "another")).isEmpty();
	}

	private static StockHistory inbound(Long productId, Long operatorMemberId, String idempotencyKey) {
		return StockHistory.byOperator(
			productId, 1, 1, StockChangeReason.INBOUND, null, operatorMemberId, idempotencyKey);
	}
}
