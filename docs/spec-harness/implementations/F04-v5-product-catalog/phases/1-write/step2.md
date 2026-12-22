# Step 2 — admin-product-write-and-detail

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자의 상품 등록·수정(`PUT`)과 관리자 상세가 F04-v5 계약의 입력 제약·응답·오류 코드를 따르게 한다. 기존 상품 서비스 네 개를 `ProductService` 하나로 합친다.

## 관련 문서

- `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/contract.md` — '입력 제약', '요청 규칙', 오류 코드와 `data`
- `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/openapi.yaml` — 관리자 등록·수정·상세의 요청·응답 모양
- `docs/spec-harness/implementations/F04-v5-product-catalog/architecture.md` — '바뀌는 것', '상세 흐름'의 관리자 상세, '등록·수정·삭제 흐름', '본문 읽기', '예외 및 실패 처리'
- `docs/spec-harness/implementations/F04-v5-product-catalog/data-model.md` — '용어', '불변식'
- `docs/spec-harness/implementations/F04-v5-product-catalog/adr.md` — ADR-L2(비관 락), ADR-L3(본문을 JSON 트리로 읽기)
- `docs/conventions/package-structure.md`('서비스를 무엇으로 가르나'), `docs/conventions/exception.md`
- 이전 step 결과: `src/main/java/com/commerce/product/domain/`의 `ProductRules`·`Product`
- `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F04-SCN-018 세 값만 넣은 등록과 다섯 값 등록이 생기고 다듬은 값이 온다 (F04-FR-008)
- F04-SCN-019 입력 제약을 어긴 등록·수정이 필드 키와 함께 거부되고 상품이 그대로다 (F04-FR-008, F04-FR-009)
- F04-SCN-020 설명·대표 사진 주소를 빼거나 비운 수정 뒤 그 값이 `null` (F04-FR-009)
- F04-SCN-021 주문 뒤 가격을 바꿔도 주문 단가·금액이 그대로 (F04-FR-009)
- F04-SCN-025 판매 중지 상품의 관리자 상세, 삭제한 상품은 `PRODUCT_NOT_FOUND` (F04-FR-011)
- F04-SCN-026 관리자 상세·등록·수정이 토큰 없이 401, 운영자 아닌 회원 403, 틀린 값·없는 번호여도 같다 (F04-FR-013)
- F04-SCN-028 같은 값 등록 둘이 번호가 다른 상품 둘이 된다. 이 step은 관리자 상세로 둘을 확인한다 (F04-FR-008)
- P-SCN-002 가격이 `int`·64비트를 넘거나 `1.5`·`1e3`·`"1000"`이면 `data.price`로 거부 (F04-SCN-019, GitHub 이슈 #480)
- P-SCN-003 판매 상태가 목록 밖·소문자·숫자면 `data.status`로 거부 (F04-SCN-019)
- P-SCN-005 경로 상품 번호가 64비트를 넘으면 관리자 상세·수정이 `PRODUCT_NOT_FOUND` (F04-SCN-011)
- P-SCN-008 재고 등록에서 없는 상품 번호면 `PRODUCT_NOT_FOUND` (P-FR-002)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·통합)과 값·경계를 그대로 쓴다. `int`를 넘는 가격에는 `int`로 좁히면 범위 안이 되는 4,294,967,297도 넣는다.
2. common에 `InvalidRequestException`과 그 전용 처리기를 더한다. 응답은 400 `INVALID_REQUEST`이고 `data`가 필드 이름과 사유의 표다.
3. presentation에 `ProductWriteRequest`(본문 `JsonNode`를 읽음)와 `ProductIdPath`를 만들고, `AdminProductCreateRequest`·`AdminProductUpdateRequest`를 없앤다.
4. `ProductErrorCode.PRODUCT_NOT_FOUND`의 응답 코드를 `PRODUCT_NOT_FOUND`로 바꾼다.
5. application에 `ProductService`를 만들어 `GetProductService`·`AdminCreateProductService`·`AdminUpdateProductService`·`AdminDeleteProductService`를 합친다. 구매자 목록·상세는 이 step에서 동작을 바꾸지 않고 옮기기만 한다. 관리자 상세를 더하고, `ProductRepository`에 `findNotDeletedByIdForUpdate`를 더하고 adapter에서 `@Lock(PESSIMISTIC_WRITE)`로 읽게 해, 수정·삭제가 이것으로 잠가 읽는다. dto는 `architecture.md`의 application dto 행대로 맞추되, `AdminProductDeleteResult`는 삭제 응답이 바뀌는 다음 step에서 지운다.
6. `StockRepository.findQuantitiesByProductIds`를 더하고 이 수량으로 등록·수정·관리자 상세 응답의 품절로 보이는지를 계산한다.
7. `AdminProductController`에 관리자 상세(`GET /admin/products/{productId}`)를 더하고 수정을 `PUT`으로 바꾼다. 모든 메서드에 `@RequireRole(ROLE_ADMIN)`.
8. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F04-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 요청 본문을 record와 Bean Validation으로 받는 것. 이유: `int`를 넘는 가격은 역직렬화에서 실패해 `data.price` 없이 거부되고, `1.5`는 1로 바뀌어 받아들여진다(ADR-L3).
- 하지 마라: 가격을 `ProductRules`에 넘기기 전에 `int`로 좁히는 것. 이유: 4,294,967,297이 1로 바뀌어 범위 안 가격으로 저장된다.
- 하지 마라: 입력 규칙을 presentation에 따로 다시 쓰는 것. 이유: `Product`와 규칙이 두 벌이 되면 어긋난다. `ProductRules`를 쓴다.
- 하지 마라: 요청 값 오류에 로그를 남기는 것. 이유: 일상 4xx다(`docs/conventions/logging.md`).
- 하지 마라: 구매자 목록·상세와 관리자 목록의 동작을 이 step에서 바꾸는 것. 이유: phase 2의 범위다.

## Acceptance Criteria

```bash
# expect: 1
test -f src/main/java/com/commerce/product/application/service/AdminCreateProductService.java
# expect: 1
test -f src/main/java/com/commerce/product/presentation/http/request/AdminProductCreateRequest.java
./gradlew test
./gradlew integrationTest
```
