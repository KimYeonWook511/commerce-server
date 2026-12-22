# Architecture: F04-v5-product-catalog

용어는 `data-model.md` '용어'를 따른다. API 형태는 가져온 `upstream/openapi.yaml`이다.

## 바뀌는 것

| 레이어 | 클래스 | 무엇을 |
| --- | --- | --- |
| presentation | `ProductController` | 목록의 `keyword`·`sort`·`page`와 상세의 `productId`를 문자열로 받아 직접 읽는다 |
| presentation | `AdminProductController` | 관리자 목록·상세를 더하고 수정을 `PUT`으로 바꾼다. 다섯 메서드 모두 `@RequireRole(ROLE_ADMIN)`. 등록·수정 본문은 JSON 트리(`JsonNode`)로 받아 `ProductWriteRequest`가 읽는다(ADR-L3). 삭제는 `data`를 `null`로 답한다 |
| presentation | `ProductWriteRequest` (기존 `AdminProductCreateRequest`·`AdminProductUpdateRequest`를 바꾼다) | 본문의 다섯 필드를 읽어 다듬고 검사한다. 설명·대표 사진 주소가 값이 없음이면 `null`로 넘긴다. 틀린 필드마다 사유를 모아 `InvalidRequestException`으로 던진다 |
| presentation | `ProductListRequest` | 검색어·정렬·페이지 번호를 읽고 검사한다. 틀린 것마다 사유를 모아 `InvalidRequestException`으로 던진다 |
| presentation | `ProductIdPath` | 경로의 상품 번호를 읽는다. ASCII 숫자만으로 이뤄진 1 이상 `Long.MAX_VALUE` 이하의 수가 아니면 `ProductException(PRODUCT_NOT_FOUND)` |
| common | `InvalidRequestException` (새로) · `GlobalExceptionHandler` | 필드 이름과 사유의 표를 담는 예외. `CustomException(CommonErrorCode.INVALID_REQUEST)`를 상속하고, 전용 처리기가 그 표를 `data`에 담아 400으로 답한다. 전용 처리기를 거치지 않아도 `CustomException` 처리기가 같은 400으로 답한다 |
| application | `ProductService` (기존 `GetProductService`·`AdminCreateProductService`·`AdminUpdateProductService`·`AdminDeleteProductService`를 합친다) | 모두 상품 도메인 안에서 끝나 한 클래스에 둔다(`package-structure.md` '서비스를 무엇으로 가르나'). 구매자 목록·상세와 관리자 목록·상세는 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`. 수정·삭제는 상품을 `findNotDeletedByIdForUpdate`로 잠가 읽는다(ADR-L2). 결과에 품절로 보이는지를 싣는다 |
| application dto | `ProductListQuery`·`ProductPageResult<T>`·`ProductSummaryResult`·`ProductDetailResult`·`AdminProductResult`·`ProductWriteCommand` | 계약의 필드. `AdminProductCreateCommand`·`AdminProductUpdateCommand`는 `ProductWriteCommand`로 합치고 `AdminProductDeleteResult`는 지운다 |
| domain | `Product` | `searchName`을 더하고, `create`·`update`가 값을 다듬고 불변식을 확인한다. `isShownSoldOut(int)`을 더한다 |
| domain | `ProductRules` (새로) | 다듬기, 값이 없음 판정, 다섯 필드의 규칙, 검색용으로 바꾸기. presentation과 `Product`가 같은 규칙을 쓴다. 가격 규칙은 `BigInteger`를 받아 범위를 보고, 범위를 통과한 값만 `int`로 바꾼다 |
| domain | `ProductSort` (새로) | `LATEST`·`PRICE_ASC`·`PRICE_DESC` |
| domain | `ProductRepository` | `count(판매 상태 목록, 검색어)`·`findPage(판매 상태 목록, 검색어, ProductSort, offset, 20)`·`findNotDeletedByIdForUpdate`를 더한다. 검색어는 `ProductRules`로 검색용으로 바꾼 값이고 없으면 `null`이다. `findVisibleProducts`는 지운다 |
| domain | `ProductErrorCode.PRODUCT_NOT_FOUND` | 응답 코드를 `PRODUCT-404`에서 `PRODUCT_NOT_FOUND`로 바꾼다(ADR `20261205-pr439-error-code-contract-name.md`) |
| domain (stock) | `StockRepository.findQuantitiesByProductIds` | 여러 상품의 재고 수량을 한 번에 읽어 상품 번호별로 돌려준다. 재고 행이 없는 상품은 0이다 |
| infrastructure | `JpaProductRepository`·`ProductRepositoryAdapter` | 아래 '목록 쿼리'. 잠가 읽기는 `@Lock(PESSIMISTIC_WRITE)` |
| infrastructure | `V25__align_product_with_input_rules.sql` | `db-schema.md` |
| load-test | `load-test/seed/products.sql`·`load-test/scenarios/popular-product-order/seed.sql` | `tbl_product`에 직접 넣는 시드라 `search_name`을 함께 넣는다. 넣는 값은 상품 이름에서 A~Z만 소문자로 바꾼 값이다 |

## 목록 흐름

구매자 목록과 관리자 목록이 같고, 판매 상태 조건만 다르다(구매자: `ON_SALE`·`SOLD_OUT`, 관리자: 셋 다).

1. `ProductListRequest`가 검색어를 다듬어 비었으면 검색하지 않고, 50자를 넘으면 `keyword` 사유를 남긴다. 정렬은 없으면 `LATEST`, 세 값과 똑같지 않으면 `sort` 사유. 페이지 번호는 없으면 1, ASCII 숫자만이 아니거나 1보다 작으면 `page` 사유. 사유가 하나라도 있으면 모두 담아 거부한다. `size` 같은 다른 매개변수는 읽지 않는다.
2. 페이지 번호는 `BigInteger`로 읽는다. 64비트를 넘는 정수도 거부하지 않는다.
3. 트랜잭션 안에서 조건에 맞는 상품 수를 센다. 건너뛸 수 `(페이지 번호 - 1) × 20`이 그 수 이상이면 상품을 읽지 않고 빈 목록을 답한다. 그 밖에는 건너뛸 수가 상품 수보다 작아 `long`에 들어간다.
4. 그 페이지의 상품 20개 이하를 읽고, 그 상품들의 재고 수량을 `findQuantitiesByProductIds`로 한 번에 읽는다.
5. 상품마다 품절로 보이는지를 계산해 싣고, 전체 상품 수와 페이지 수 `ceil(전체 / 20)`을 싣는다.

트랜잭션이 첫 읽기 시점의 데이터를 끝까지 보여 주므로, 응답 하나의 개수·상품·재고가 같은 때의 것이다.

## 목록 쿼리

- 조건: `deletedAt is null`, 판매 상태가 주어진 목록 안, 검색어가 있으면 `searchName like :pattern escape '\'`.
- `:pattern`은 저장소가 받은 검색어에서 `\`·`%`·`_` 앞에 `\`를 붙이고 앞뒤에 `%`를 둔 값이다. adapter는 이것만 한다. 검색용으로 바꾸는 것은 service가 `ProductRules`로 하고 넘긴다.
- 정렬: `LATEST`는 `createdAt desc, id desc`, `PRICE_ASC`는 `price asc, createdAt desc, id desc`, `PRICE_DESC`는 `price desc, createdAt desc, id desc`. 마지막의 `id desc`가 등록한 때가 같은 상품의 순서를 고정한다.

## 상세 흐름

- 구매자 상세: 상품 번호를 읽고(`ProductIdPath`), 구매자에게 보이는 상품을 찾는다. 없으면 `PRODUCT_NOT_FOUND`. 재고 수량을 읽어 품절로 보이는지와 함께 싣는다.
- 관리자 상세: 삭제하지 않은 상품을 찾는다. 없으면 `PRODUCT_NOT_FOUND`. 재고 수량으로 품절로 보이는지를 싣는다.

## 등록·수정·삭제 흐름

1. 로그인과 운영자 권한은 토큰 필터와 인가 인터셉터가 컨트롤러보다 먼저 본다(기존과 같다). 그래서 입력이 틀렸거나 없는 상품이어도 401·403이 먼저다.
2. 등록·수정은 본문을 `ProductWriteRequest`로 읽고 검사한다. 수정은 그다음 경로의 상품 번호를 읽는다. 입력 제약이 상품이 있는지보다 먼저다.
3. 수정·삭제는 삭제하지 않은 상품을 잠가 읽는다. 없으면 `PRODUCT_NOT_FOUND`. 잠금은 트랜잭션이 끝날 때 풀린다.
4. 등록·수정 응답은 관리자 상세와 같은 모양이고 재고 수량을 읽어 품절로 보이는지를 싣는다.

## 본문 읽기 (`ProductWriteRequest`)

값의 범위는 `data-model.md` '불변식'이 정본이다. 여기는 JSON에서 어떻게 읽는지만 적는다.

| 필드 | 받는 JSON 값 | 틀렸을 때의 사유 |
| --- | --- | --- |
| `name` | 문자열 | 없음·`null`·문자열이 아님, 불변식 1을 어김 |
| `price` | 정수 토큰. `1.5`·`1e3`·문자열은 받지 않는다. `BigInteger`로 읽는다 | 없음·`null`·정수가 아님, 불변식 2를 어김 |
| `status` | 문자열이고 불변식 3의 세 값 중 하나와 똑같은 것 | 없음·`null`·그 밖의 값 |
| `description` | 없음·`null`·문자열 | 문자열이 아님, 값이 없음이 아니고 불변식 4를 어김 |
| `imageUrl` | 없음·`null`·문자열 | 문자열이 아님, 값이 없음이 아니고 불변식 5를 어김 |

- 판정 순서는 `data-model.md` '용어'의 값이 없음을 따른다.
- 1,000자리를 넘는 가격 숫자는 Jackson이 본문 읽기를 거부해 `data` 없이 `INVALID_REQUEST`로 답한다. 알려진 한계다.

- 본문이 JSON 객체가 아니거나 JSON으로 읽을 수 없으면 필드를 가릴 수 없어 기존처럼 `data` 없이 `INVALID_REQUEST`다.
- 다섯 필드 밖의 키는 읽지 않는다.

## 예외 및 실패 처리

- 요청 값 오류: `InvalidRequestException` → 400 `INVALID_REQUEST`, `data`는 필드 이름과 사유. 처리기는 로그를 남기지 않는다(기존 `MethodArgumentNotValidException` 처리와 같다).
- 삭제한 상품에 `Product.update`·`softDelete`를 부름: `IllegalStateException`. 코드 결함일 때만 나고 공통 처리기가 500으로 답한다.
- 없는 상품: `ProductException(PRODUCT_NOT_FOUND)` → 404.
- 잠금 대기 시간을 넘김·데드락: 기존 공통 처리기(`PessimisticLockingFailureException` → 500 `INTERNAL_ERROR`)를 그대로 쓴다. 이유는 ADR-L2.
- 로그: 등록·수정·삭제의 INFO 로그(상품 번호)는 기존과 같다.

## 의존 방향

- 상품 조회가 재고 수량을 읽는 것은 기존처럼 product application이 stock의 `StockRepository`를 부른다(`docs/architecture.md` 도메인 책임의 `product` 항목 "상세는 상품 정보 + 현재 재고를 조합한다"). 재고를 바꾸지 않는다.
- common의 `InvalidRequestException`은 어떤 도메인도 모른다(ArchUnit `commonIsLeaf`).

## 테스트 포인트

`verification.md`가 정본이다. 검색·정렬·잠금은 MySQL에 기대어 Testcontainers 통합·동시성 테스트로 본다. 요청 값 검사와 권한 순서는 `@WebMvcTest`로 본다.
