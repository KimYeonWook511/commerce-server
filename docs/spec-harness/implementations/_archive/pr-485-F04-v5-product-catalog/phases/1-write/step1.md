# Step 1 — product-rules-and-migration

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

상품 값의 규칙을 domain의 `ProductRules`와 `Product`에 모으고, 기존 상품을 그 규칙에 맞추는 Flyway V25를 더한다.

## 관련 문서

- `docs/spec-harness/implementations/F04-v5-product-catalog/data-model.md` — '용어'(값이 없음, 글자 수, 검색용 이름, 품절로 보인다), '상태 전이', '불변식' 전체
- `docs/spec-harness/implementations/F04-v5-product-catalog/db-schema.md` — 컬럼 변경과 '마이그레이션 고려사항'의 1~6단계
- `docs/spec-harness/implementations/F04-v5-product-catalog/adr.md` — ADR-L1(검색용 이름), ADR-L4(기존 상품 정리)
- `docs/spec-harness/implementations/F04-v5-product-catalog/architecture.md` — '바뀌는 것'의 domain 행과 load-test 행
- `docs/spec-harness/implementations/F04-v5-product-catalog/verification.md` — 머리의 '마이그레이션' 방법
- `docs/spec-harness/implementations/F04-v5-product-catalog/spec.md` — `## Clarifications`(기존 상품 정리 결정)
- `docs/conventions/persistence.md`, `docs/conventions/testing.md`
- 기존 마이그레이션 테스트의 모양: `src/test/java/com/commerce/payment/infrastructure/persistence/RefundMemberKeyMigrationIntegrationTest.java`
- `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- P-SCN-007 입력 제약을 어긴 기존 상품이 마이그레이션 뒤 고쳐지거나 삭제한 상품이 된다 (P-FR-001)
- `data-model.md` 불변식 1~8을 `Product`가 지킨다: 다듬기, 범위 밖 값 거절, 검색용 이름, 삭제한 상품의 `update`·`softDelete` 거절 (F04-FR-008, F04-FR-009, F04-FR-010)
- F04-SCN-013의 판정 규칙: `isShownSoldOut(int)`이 판매 상태 품절이거나 재고 0이면 참 (F04-FR-006)
- 기존 동작 유지: 지금의 상품 API·주문·장바구니 테스트가 그대로 통과한다

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법과 값·경계를 그대로 쓴다. 엔티티 규칙은 domain 단위 테스트, 마이그레이션은 `verification.md`의 '마이그레이션' 방법(전용 컨테이너, V24까지 적용, 위반 행 삽입, V25 적용)으로 쓴다. 위반 행에는 `db-schema.md` 각 단계가 다루는 값과, 이미 삭제한 상품, 잘라서 U+0020만 남는 설명, 가격이 범위 밖이면서 이름이 앞뒤 공백을 포함해 50자를 넘는 상품을 넣는다.
2. domain에 `ProductRules`를 만든다. 다듬기(앞뒤 U+0020 떼기), 값이 없음 판정, 이름·가격·설명·대표 사진 주소의 규칙(가격 규칙은 `BigInteger`를 받아 범위를 보고, 범위를 통과한 값만 `int`로 바꾼다), 검색용으로 바꾸기(A~Z만 소문자)를 담는다. 글자 수는 UTF-16 코드 단위로 센다. 다음 step의 presentation도 이 규칙을 그대로 쓴다.
3. `Product`에 `searchName`을 더한다. `create`·`update`가 `ProductRules`로 다듬고 불변식을 확인해 어기면 `IllegalArgumentException`을 던지고, `searchName`을 이름에서 만든다. `update`·`softDelete`는 삭제한 상품이면 `IllegalStateException`을 던진다. `isShownSoldOut(int stockQuantity)`을 더한다. `isSoldOut()`은 뜻을 바꾸지 않는다.
4. `src/main/resources/db/migration/V25__align_product_with_input_rules.sql`을 `db-schema.md`의 단계 순서대로 쓴다.
5. `load-test/seed/products.sql`과 `load-test/scenarios/popular-product-order/seed.sql`의 `tbl_product` INSERT에 `search_name`을 넣는다. 값은 이름에서 A~Z만 소문자로 바꾼 값이다.
6. 엔티티를 만드는 기존 코드와 테스트가 새 규칙(가격 상한, 이름 길이 등) 때문에 깨지면 테스트 데이터를 규칙에 맞게 고친다.
7. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F04-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 이미 적용된 V1~V24 스크립트를 고치는 것. 이유: Flyway checksum이 어긋나 이미 적용된 DB가 깨진다(`persistence.md`).
- 하지 마라: 검색용 이름을 MySQL `LOWER()`나 collation에 맡기는 것. 이유: 악센트·전각을 같게 보아 P-SCN-006과 어긋난다(ADR-L1).
- 하지 마라: 1~4단계에서 숨길 상품을 빼는 것. 이유: 1~4단계는 숨길 상품과 삭제한 상품을 포함한 모든 행에 해야 6단계의 컬럼 축소가 실패하지 않는다(`db-schema.md`).
- 하지 마라: 5단계에서 `deleted_at` 말고 다른 값을 바꾸는 것. 이유: 가격은 범위 밖이어도 그대로 두고 숨기기로 정했다(`spec.md` Clarifications).
- 하지 마라: 이 step에서 API 요청·응답, 서비스 클래스를 바꾸는 것. 이유: 다음 step의 범위다.

## Acceptance Criteria

```bash
test -f src/main/resources/db/migration/V25__align_product_with_input_rules.sql
./gradlew test
./gradlew integrationTest
```
