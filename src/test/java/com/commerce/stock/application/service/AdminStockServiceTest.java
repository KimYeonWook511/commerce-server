package com.commerce.stock.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.common.exception.ErrorCode;
import com.commerce.common.exception.InvalidRequestException;
import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockHistoryPageResult;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class AdminStockServiceTest {

	private static final Long PRODUCT_ID = 1L;
	private static final Long OPERATOR_ID = 10L;
	private static final String KEY = "key";

	@Mock
	private StockRepository stockRepository;

	@Mock
	private StockHistoryRepository stockHistoryRepository;

	@Mock
	private ProductRepository productRepository;

	@Mock
	private MemberRepository memberRepository;

	@InjectMocks
	private AdminStockService adminStockService;

	@DisplayName("재고 행을 가장 먼저 잠근 뒤 재고 멱등 키, 상품 순으로 읽고 재고와 이력을 저장한다")
	@Test
	void change_whenAccepted_locksStockBeforeAnyRead() {
		// given
		Stock stock = lockedStock(15);
		givenProduct();

		// when
		int stockQuantity = adminStockService.change(command(-4, StockChangeReason.DISPOSAL, "broken")).stockQuantity();

		// then
		assertThat(stockQuantity).isEqualTo(11);
		assertThat(stock.getQuantity()).isEqualTo(11);
		InOrder order = inOrder(stockRepository, stockHistoryRepository, productRepository);
		order.verify(stockRepository).findByProductIdWithPessimisticLock(PRODUCT_ID);
		order.verify(stockHistoryRepository).findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, KEY);
		order.verify(productRepository).findNotDeletedProduct(PRODUCT_ID);
		order.verify(stockRepository).save(stock);
		ArgumentCaptor<StockHistory> saved = ArgumentCaptor.forClass(StockHistory.class);
		order.verify(stockHistoryRepository).save(saved.capture());
		assertThat(saved.getValue().getQuantityChange()).isEqualTo(-4);
		assertThat(saved.getValue().getStockQuantity()).isEqualTo(11);
		assertThat(saved.getValue().getReason()).isEqualTo(StockChangeReason.DISPOSAL);
		assertThat(saved.getValue().getMemo()).isEqualTo("broken");
		assertThat(saved.getValue().getOperatorMemberId()).isEqualTo(OPERATOR_ID);
		assertThat(saved.getValue().getIdempotencyKey()).isEqualTo(KEY);
	}

	@DisplayName("묶인 재고 멱등 키로 같은 내용이 오면 상품을 보지 않고 그 이력의 바뀐 뒤 재고 수량으로 답하며 저장하지 않는다")
	@Test
	void change_whenKeyBoundToSameChange_returnsFirstResultWithoutSaving() {
		// given
		Stock stock = lockedStock(3);
		givenBoundInbound();

		// when
		int stockQuantity = adminStockService.change(command(10, StockChangeReason.INBOUND, null)).stockQuantity();

		// then
		assertThat(stockQuantity).isEqualTo(15);
		assertThat(stock.getQuantity()).isEqualTo(3);
		then(productRepository).shouldHaveNoInteractions();
		assertNothingSaved();
	}

	@DisplayName("묶인 재고 멱등 키로 다른 내용이 오면 STOCK_IDEMPOTENCY_KEY_CONFLICT로 거부하고 저장하지 않는다")
	@Test
	void change_whenKeyBoundToOtherChange_throwsConflict() {
		// given
		lockedStock(3);
		givenBoundInbound();

		// when & then
		assertStockRejected(command(11, StockChangeReason.INBOUND, null), StockErrorCode.STOCK_IDEMPOTENCY_KEY_CONFLICT);
		then(productRepository).shouldHaveNoInteractions();
		assertNothingSaved();
	}

	@DisplayName("상품 번호가 없으면 잠그지 않고 재고 멱등 키를 먼저 본 뒤 PRODUCT_NOT_FOUND로 거부한다")
	@Test
	void change_whenProductIdMissing_checksKeyThenThrowsNotFound() {
		// given
		StockChangeCommand command = StockChangeCommand.builder()
			.operatorMemberId(OPERATOR_ID).idempotencyKey(KEY).quantityChange(10).reason(StockChangeReason.INBOUND)
			.build();

		// when & then
		assertThatThrownBy(() -> adminStockService.change(command))
			.isInstanceOfSatisfying(ProductException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND));
		then(stockRepository).shouldHaveNoInteractions();
		then(stockHistoryRepository).should().findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, KEY);
	}

	@DisplayName("삭제한 상품이면 PRODUCT_NOT_FOUND로 거부하고 재고를 바꾸지 않는다")
	@Test
	void change_whenProductDeleted_throwsNotFound() {
		// given
		Stock stock = lockedStock(3);

		// when & then
		assertThatThrownBy(() -> adminStockService.change(command(10, StockChangeReason.INBOUND, null)))
			.isInstanceOfSatisfying(ProductException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND));
		assertThat(stock.getQuantity()).isEqualTo(3);
		assertNothingSaved();
	}

	@DisplayName("상품은 있는데 재고 행이 없으면 결함이라 서버 오류로 끝낸다")
	@Test
	void change_whenStockRowMissing_throwsInternalError() {
		// given
		givenProduct();

		// when & then
		assertStockRejected(command(10, StockChangeReason.INBOUND, null), StockErrorCode.STOCK_NOT_FOUND);
		assertThat(StockErrorCode.STOCK_NOT_FOUND.getCode()).isEqualTo("INTERNAL_ERROR");
	}

	@DisplayName("재고 상한을 넘게 늘리면 STOCK_LIMIT_EXCEEDED, 재고보다 많이 줄이면 STOCK_NOT_ENOUGH로 거부하고 저장하지 않는다")
	@Test
	void change_whenLimitExceededOrNotEnough_throws() {
		// given
		lockedStock(999_995);
		givenProduct();
		assertStockRejected(command(6, StockChangeReason.INBOUND, null), StockErrorCode.STOCK_LIMIT_EXCEEDED);

		lockedStock(3);
		assertStockRejected(command(-4, StockChangeReason.DISPOSAL, null), StockErrorCode.STOCK_NOT_ENOUGH);

		assertNothingSaved();
	}

	@DisplayName("페이지 번호가 틀려도 상품이 없으면 PRODUCT_NOT_FOUND, 상품이 있으면 data.page와 함께 INVALID_REQUEST다")
	@Test
	void getHistories_whenPageInvalid_checksProductFirst() {
		assertThatThrownBy(() -> adminStockService.getHistories(PRODUCT_ID, null))
			.isInstanceOf(ProductException.class);

		givenProduct();
		assertThatThrownBy(() -> adminStockService.getHistories(PRODUCT_ID, null))
			.isInstanceOfSatisfying(InvalidRequestException.class,
				ex -> assertThat(ex.getErrors()).containsOnlyKeys("page"));
	}

	@DisplayName("건너뛸 수가 전체 이력 수 이상이면 64비트를 넘어도 이력을 읽지 않고 빈 목록과 전체 이력 수를 준다")
	@Test
	void getHistories_whenOffsetBeyondTotal_returnsEmptyPage() {
		// given
		givenProduct();
		given(stockHistoryRepository.countByProductId(PRODUCT_ID)).willReturn(20L);

		// when & then
		for (BigInteger page : List.of(BigInteger.TWO, BigInteger.TWO.pow(64).add(BigInteger.ONE))) {
			assertThat(adminStockService.getHistories(PRODUCT_ID, page))
				.isEqualTo(new StockHistoryPageResult(20, 1, List.of()));
		}
		then(stockHistoryRepository).should(never()).findPageByProductId(anyLong(), anyLong(), anyInt());
	}

	private Stock lockedStock(int quantity) {
		Stock stock = Stock.create(PRODUCT_ID, quantity);
		given(stockRepository.findByProductIdWithPessimisticLock(PRODUCT_ID)).willReturn(Optional.of(stock));
		return stock;
	}

	private void givenProduct() {
		given(productRepository.findNotDeletedProduct(PRODUCT_ID))
			.willReturn(Optional.of(Product.create("product", 1000, null, null, ProductStatus.ON_SALE)));
	}

	private void givenBoundInbound() {
		given(stockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(OPERATOR_ID, KEY)).willReturn(Optional.of(
			StockHistory.byOperator(PRODUCT_ID, 10, 15, StockChangeReason.INBOUND, null, OPERATOR_ID, KEY)));
	}

	private void assertStockRejected(StockChangeCommand command, ErrorCode errorCode) {
		assertThatThrownBy(() -> adminStockService.change(command))
			.isInstanceOfSatisfying(StockException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(errorCode));
	}

	private void assertNothingSaved() {
		then(stockRepository).should(never()).save(any());
		then(stockHistoryRepository).should(never()).save(any());
	}

	private static StockChangeCommand command(int quantityChange, StockChangeReason reason, String memo) {
		return StockChangeCommand.builder()
			.operatorMemberId(OPERATOR_ID)
			.idempotencyKey(KEY)
			.productId(PRODUCT_ID)
			.quantityChange(quantityChange)
			.reason(reason)
			.memo(memo)
			.build();
	}
}
