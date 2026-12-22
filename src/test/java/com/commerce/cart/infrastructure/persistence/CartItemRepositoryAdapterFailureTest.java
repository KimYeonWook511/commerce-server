package com.commerce.cart.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;

/** 장바구니 쓰기의 DB 오류 가운데 무엇을 겹쳐서 진 것으로 바꾸는지 본다 */
@ExtendWith(MockitoExtension.class)
class CartItemRepositoryAdapterFailureTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long PRODUCT_ID = 100L;

	@Mock
	private JpaCartItemRepository jpaCartItemRepository;

	@InjectMocks
	private CartItemRepositoryAdapter adapter;

	@DisplayName("담기·수량 변경·삭제의 데드락은 겹쳐서 졌다는 예외로 바꾼다")
	@Test
	void write_whenDeadlock_throwsChangedConcurrently() {
		DataAccessException deadlock = lockFailure("Deadlock found when trying to get lock", "40001", 1213);
		givenEveryWriteFails(deadlock);

		writes().forEach(write -> assertThatThrownBy(write::run)
			.isInstanceOf(CartChangedConcurrentlyException.class)
			.hasCause(deadlock));
	}

	@DisplayName("락 대기 시간 초과는 바꾸지 않고 그대로 올린다")
	@Test
	void write_whenLockWaitTimedOut_propagates() {
		DataAccessException lockWaitTimeout = lockFailure("Lock wait timeout exceeded", "40001", 1205);
		givenEveryWriteFails(lockWaitTimeout);

		writes().forEach(write -> assertThatThrownBy(write::run).isSameAs(lockWaitTimeout));
	}

	@DisplayName("같은 회원의 같은 상품이 이미 있다는 유일 제약 위반은 겹쳐서 졌다는 예외로 바꾼다")
	@Test
	void insertIfNotFull_whenSameProductExists_throwsChangedConcurrently() {
		DataAccessException duplicate = violation("tbl_cart_item.uk_cart_item_member_product");
		given(jpaCartItemRepository.insertIfNotFull(any(), any(), anyInt(), anyInt(), any())).willThrow(duplicate);

		assertThatThrownBy(() -> adapter.insertIfNotFull(CartItem.create(MEMBER_ID, PRODUCT_ID, 1)))
			.isInstanceOf(CartChangedConcurrentlyException.class)
			.hasCause(duplicate);
	}

	@DisplayName("다른 제약 위반은 바꾸지 않고 그대로 올린다")
	@Test
	void insertIfNotFull_whenOtherConstraintViolated_propagates() {
		DataAccessException other = violation("tbl_cart_item.uk_other");
		DataAccessException unnamed = violation(null);
		given(jpaCartItemRepository.insertIfNotFull(any(), any(), anyInt(), anyInt(), any()))
			.willThrow(other, unnamed);

		assertThatThrownBy(() -> adapter.insertIfNotFull(CartItem.create(MEMBER_ID, PRODUCT_ID, 1))).isSameAs(other);
		assertThatThrownBy(() -> adapter.insertIfNotFull(CartItem.create(MEMBER_ID, PRODUCT_ID, 1))).isSameAs(unnamed);
	}

	private void givenEveryWriteFails(DataAccessException failure) {
		given(jpaCartItemRepository.addQuantity(any(), any(), anyInt(), anyInt(), any())).willThrow(failure);
		given(jpaCartItemRepository.insertIfNotFull(any(), any(), anyInt(), anyInt(), any())).willThrow(failure);
		given(jpaCartItemRepository.changeQuantity(any(), any(), anyInt(), any())).willThrow(failure);
		given(jpaCartItemRepository.deleteAll(any(), any())).willThrow(failure);
	}

	private Stream<Runnable> writes() {
		return Stream.of(
			() -> adapter.addQuantity(MEMBER_ID, PRODUCT_ID, 1),
			() -> adapter.insertIfNotFull(CartItem.create(MEMBER_ID, PRODUCT_ID, 1)),
			() -> adapter.changeQuantity(MEMBER_ID, PRODUCT_ID, 1),
			() -> adapter.deleteAll(MEMBER_ID, List.of(PRODUCT_ID))
		);
	}

	private static DataAccessException lockFailure(String message, String sqlState, int errorCode) {
		return new CannotAcquireLockException(message, new SQLException(message, sqlState, errorCode));
	}

	private static DataAccessException violation(String constraintName) {
		return new DataIntegrityViolationException("could not execute statement", new ConstraintViolationException(
			"Duplicate entry", new SQLException("Duplicate entry", "23000", 1062), constraintName));
	}
}
