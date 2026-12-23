package com.commerce.stock.application.service;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.common.exception.InvalidRequestException;
import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockChangeResult;
import com.commerce.stock.application.dto.StockHistoryPageResult;
import com.commerce.stock.application.dto.StockHistoryResult;
import com.commerce.stock.application.dto.StockResult;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 운영자의 재고 조회·늘리기·줄이기·이력 조회. 상품과 회원은 읽기만 한다 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminStockService {

	/** 이력 한 페이지의 줄 수. 요청으로 바꿀 수 없다 */
	public static final int PAGE_SIZE = 20;

	private static final String PAGE = "page";
	private static final String PAGE_REASON = "페이지 번호는 1 이상인 정수여야 합니다";

	private final StockRepository stockRepository;
	private final StockHistoryRepository stockHistoryRepository;
	private final ProductRepository productRepository;
	private final MemberRepository memberRepository;

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public StockResult getStock(Long productId) {
		Product product = findProduct(productId);
		int stockQuantity = stockRepository.findQuantityByProductId(productId)
			.orElseThrow(() -> new StockException(StockErrorCode.STOCK_NOT_FOUND));
		return new StockResult(productId, stockQuantity, product.isShownSoldOut(stockQuantity));
	}

	/**
	 * 늘리거나 줄인다. 같은 재고 멱등 키로 다시 온 같은 내용은 재고를 바꾸지 않고 처음의 바뀐 뒤 재고 수량으로 답한다.
	 *
	 * <p>재고 행을 잠그기 전에 DB를 읽지 않는다. 반복 읽기는 잠그지 않는 첫 조회 때의 상태를 끝까지 보여 줘서, 먼저
	 * 읽으면 잠금을 기다리는 동안 앞 요청이 커밋한 이력이 보이지 않아 다시 온 요청이 재고 부족으로 거부된다.
	 */
	@Transactional
	public StockChangeResult change(StockChangeCommand command) {
		Long productId = command.productId();
		Optional<Stock> lockedStock = productId == null
			? Optional.empty()
			: stockRepository.findByProductIdWithPessimisticLock(productId);

		Optional<StockHistory> bound = stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(
			command.operatorMemberId(), command.idempotencyKey());
		if (bound.isPresent()) {
			return replay(bound.get(), command);
		}

		findProduct(productId);
		Stock stock = lockedStock.orElseThrow(() -> new StockException(StockErrorCode.STOCK_NOT_FOUND));
		if (command.quantityChange() > 0) {
			stock.increaseByOperator(command.quantityChange());
		} else {
			stock.decrease(-command.quantityChange());
		}
		stockRepository.save(stock);
		stockHistoryRepository.save(StockHistory.byOperator(
			productId,
			command.quantityChange(),
			stock.getQuantity(),
			command.reason(),
			command.memo(),
			command.operatorMemberId(),
			command.idempotencyKey()
		));

		log.info("재고 운영 변경 productId={} quantityChange={} reason={} operatorMemberId={} stockQuantity={}",
			productId, command.quantityChange(), command.reason(), command.operatorMemberId(), stock.getQuantity());
		return new StockChangeResult(stock.getQuantity());
	}

	/** 없는 상품을 틀린 페이지 번호보다 먼저 거부하도록, 틀린 페이지 번호는 null로 받는다 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public StockHistoryPageResult getHistories(Long productId, BigInteger page) {
		findProduct(productId);
		if (page == null) {
			throw new InvalidRequestException(Map.of(PAGE, PAGE_REASON));
		}

		long totalCount = stockHistoryRepository.countByProductId(productId);
		long totalPages = (totalCount + PAGE_SIZE - 1) / PAGE_SIZE;

		// 건너뛸 수는 64비트를 넘을 수 있어, 전체 이력 수보다 작은 것을 본 뒤에만 long으로 바꾼다.
		BigInteger offset = page.subtract(BigInteger.ONE).multiply(BigInteger.valueOf(PAGE_SIZE));
		if (offset.compareTo(BigInteger.valueOf(totalCount)) >= 0) {
			return new StockHistoryPageResult(totalCount, totalPages, List.of());
		}

		List<StockHistory> histories = stockHistoryRepository.findPageByProductId(
			productId, offset.longValueExact(), PAGE_SIZE);
		Map<Long, String> usernames = operatorUsernames(histories);
		return new StockHistoryPageResult(totalCount, totalPages, histories.stream()
			.map(history -> StockHistoryResult.from(history, usernames.get(history.getOperatorMemberId())))
			.toList());
	}

	private static StockChangeResult replay(StockHistory bound, StockChangeCommand command) {
		if (!bound.isSameChange(command.productId(), command.quantityChange(), command.reason(), command.memo())) {
			throw new StockException(StockErrorCode.STOCK_IDEMPOTENCY_KEY_CONFLICT);
		}
		return new StockChangeResult(bound.getStockQuantity());
	}

	private Product findProduct(Long productId) {
		return Optional.ofNullable(productId)
			.flatMap(productRepository::findNotDeletedProduct)
			.orElseThrow(() -> new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND));
	}

	private Map<Long, String> operatorUsernames(List<StockHistory> histories) {
		List<Long> memberIds = histories.stream()
			.map(StockHistory::getOperatorMemberId)
			.filter(Objects::nonNull)
			.distinct()
			.toList();
		Map<Long, String> usernames = new HashMap<>();
		memberRepository.findAllByIds(memberIds)
			.forEach(member -> usernames.put(member.getId(), member.getUsername()));
		return usernames;
	}
}
