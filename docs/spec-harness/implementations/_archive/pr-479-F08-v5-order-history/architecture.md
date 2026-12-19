# Architecture: F08-v5-order-history

용어는 `data-model.md` '용어'를 따른다.

## 바뀌는 것

| 레이어 | 클래스 | 무엇을 |
| --- | --- | --- |
| presentation | `OrderController` | 목록의 `cursor`·`size`와 주문 상세의 `orderId`를 문자열로 받아 직접 읽고, 정수가 아니거나 비었거나 범위를 벗어나면 `INVALID_REQUEST`로 거부한다. 로그인하지 않은 호출은 토큰 필터가 컨트롤러보다 먼저 401로 끊는다 |
| application | `OrderQueryService` | 목록·주문 상세를 아래 흐름으로 읽는다. 진행 중인 주문 조회는 지금 시각을 `LocalDateTime.now(clock)`으로 읽는다. 세 메서드 모두 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`다 |
| application port | `OrderHistoryPaymentReader` (지금의 `OrderPaymentReader`를 바꾼다) | 보일 만한 시도가 있는 주문 번호를 나눠 읽기, 주문마다 구분과 환불 요약에 필요한 결제 사실 읽기 |
| application dto | `OrderHistoryResult`·`OrderHistoryDetailResult`·`RefundSummaryResult`·`OrderItemResult` | 계약의 필드. 주문한 때는 `OffsetDateTime` |
| domain (order) | `OrderHistoryStatus`·`OrderRefundSummary` | 계약 표로 구분을 정하고, 환불 요약의 금액·상태·없음을 정한다 |
| domain (payment) | `RefundStatus.isCompleted()` | 환불 하나가 완료인지 |
| infrastructure | `OrderHistoryPaymentReaderAdapter` (payment) | 위 port의 구현. 결제·환불 테이블만 읽는다. 확인 중·`SUCCEEDED`·`REJECTED` 세 사실과 보일 만한 상태 집합을 `PaymentStatus`에서 이 한 곳에서 만들어 쿼리 인자로 넘기고, 완료가 아닌 환불 상태는 `RefundStatus.isCompleted()`로 만든다 |

없어지는 것: `OrderPaymentResult`·`OrderPaymentStatus`·`OrderRefundStatus`·`OrderPaymentSummary`, `OrderQueryService.unpayableByOrderId`, `PaymentRepository.findLatestByOrderIds`와 그 JPA 쿼리.

## 목록 흐름

위 트랜잭션 하나에서 아래를 차례로 한다. 이 트랜잭션은 첫 읽기 때의 모습을 끝까지 보여 주므로, 응답 하나의 값이 같은 때의 것이다.

1. port가 그 회원의 보일 만한 시도가 있는 주문 번호를 읽는다. 주문 번호마다 한 번만 세고, `cursor`보다 작은 번호 가운데 큰 것부터(내림차순) `size + 1`개다. `cursor`가 없으면 가장 큰 번호부터다.
2. 그 번호의 주문을 품목과 함께 읽되 회원 번호로 한 번 더 거른다. 품목은 품목 순서로 세우고, 첫 품목은 그 첫 번째다.
3. 상품 이름을 한 번에 읽는다(지금과 같다).
4. port가 그 주문들의 결제 사실을 한 번에 읽는다. 주문마다 확인 중·`SUCCEEDED`·`REJECTED` 시도가 있는지, 취소 환불과 불성립 환불 각각의 금액·환불 행 수·완료가 아닌 환불 행이 있는지다. 환불 행 수는 완료된 행도 센다.
5. `OrderHistoryStatus.of`로 구분을, `OrderRefundSummary.of`로 환불 요약을 정한다. 구분이 없는 주문(불변식 2가 깨진 때뿐)은 빼고 ERROR 로그를 주문 번호·회원 번호와 함께 남긴다.
6. 1에서 `size`개를 넘겨 읽었으면 `size`번째 주문 번호를 `nextCursor`로 준다.

## 주문 상세 흐름

1. 주문을 품목과 함께 회원 번호로 읽는다. 없으면 `ORDER_NOT_FOUND`.
2. 목록 흐름 4단계를 한다. 보일 만한 결제 시도가 하나도 없으면(결제 전·실패·중단뿐) 목록과 같은 기준으로 로그 없이 `ORDER_NOT_FOUND`다.
3. 목록 흐름 5단계와 같다. 구분이 없으면 목록과 같은 ERROR 로그를 남기고 `ORDER_NOT_FOUND`.
4. 품목은 품목 순서다.

## 쿼리 수

목록은 주문 번호 1, 주문과 품목 1, 상품 이름 1, 결제 사실 2(시도 1, 환불 1)로 주문 수와 상관없이 같다. 주문 상세는 주문 1, 상품 이름 1, 결제 사실 2다.

## 의존 방향

조회는 지금처럼 order의 port를 payment infrastructure가 구현한다(`docs/architecture.md` 도메인 책임의 `order` 항목). 주문 내역 조회 경로의 order application과 domain은 payment 도메인을 모른다. 취소 응답의 환불 상태 판정(`OrderCancelRefundStatus.from`)과 운영자 환불 응답(`RefundRetryResult`)은 이번 범위 밖이라 `RefundStatus.isCompleted()`로 바꾸지 않는다.
