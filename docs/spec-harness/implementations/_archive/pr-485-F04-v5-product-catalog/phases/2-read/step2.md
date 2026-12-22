# Step 2 — buyer-product-detail

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

구매자 상품 상세가 계약의 일곱 값과 `PRODUCT_NOT_FOUND` 규칙을 따르고, 목록·상세에 걸친 시나리오를 모두 확인한다.

## 관련 문서

- `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/contract.md`, `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/openapi.yaml` — 구매자 상세의 응답과 오류
- `docs/spec-harness/implementations/F04-v5-product-catalog/architecture.md` — '상세 흐름'의 구매자 상세, '바뀌는 것'의 `ProductIdPath`
- `docs/spec-harness/implementations/F04-v5-product-catalog/data-model.md` — '용어'의 구매자에게 보이는 상품·품절로 보인다
- 이전 step 결과: `ProductService`의 목록, `ProductIdPath`
- `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F04-SCN-010 로그인 없이 상세에 일곱 값 (F04-FR-005)
- F04-SCN-011 판매 중지·삭제·없는 번호와 `0`·`-1`·`abc`가 같은 `PRODUCT_NOT_FOUND` (F04-FR-005, F04-FR-010)
- F04-SCN-012 설명의 줄바꿈과 `<script>`가 바뀌지 않고 그대로 온다 (F04-FR-005)
- F04-SCN-013 품절로 보이는지(상세) (F04-FR-006)
- F04-SCN-014 응답의 `soldOut`은 F04-SCN-013으로 확인한다 (F04-FR-006)
- F04-SCN-015 등록만 한 상품이 상세에 품절로 보인다 (F04-FR-006, F04-FR-008)
- F04-SCN-016 재고를 0으로 줄이면 `soldOut=true`이고 관리자 상세의 판매 상태는 `ON_SALE`, 다시 늘리면 `false` (F04-FR-006, F04-FR-012)
- F04-SCN-017 수정 뒤 보낸 목록·상세 조회에 바뀐 값이 온다 (F04-FR-007, F04-FR-009)
- F04-SCN-022 판매 중지로 바꾸면 구매자 상세에서 빠지고 되돌리면 다시 보인다 (F04-FR-009, F04-FR-011)
- F04-SCN-023 삭제 뒤 네 조회(구매자·관리자 목록·상세)에서 보이지 않는다 (F04-FR-010)
- P-SCN-001 수정과 겹친 삭제 뒤 구매자 목록·상세에 다시 보이지 않는다 (F04-SCN-027)
- P-SCN-005 경로 상품 번호가 64비트를 넘으면 구매자 상세가 `PRODUCT_NOT_FOUND` (F04-SCN-011)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법과 값·경계를 그대로 쓴다. 앞 step·phase의 테스트가 이미 확인한 경우는 구매자 상세와 목록 쪽 확인만 더한다.
2. `ProductController` 상세가 경로 상품 번호를 `ProductIdPath`로 읽게 하고, `ProductService`의 구매자 상세가 `findQuantitiesByProductIds`의 수량으로 품절로 보이는지를 싣게 한다.
3. 지금 쓰이지 않게 된 dto·메서드가 남았으면 지운다.
4. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F04-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 숨긴 상품과 없는 상품의 응답을 다르게 하는 것. 이유: 상품 번호를 하나씩 넣어 판매 중지 상품이 있는지 알 수 있게 된다.
- 하지 마라: 설명을 서버에서 이스케이프하거나 바꾸는 것. 이유: 계약이 적은 값 그대로 돌려주라고 정했다. 화면 표시는 웹이 맡는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
