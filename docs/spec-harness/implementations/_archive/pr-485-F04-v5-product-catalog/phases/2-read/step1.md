# Step 1 — product-list

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

구매자 상품 목록과 관리자 상품 목록이 검색·정렬·20개씩 나눠 보기·품절 표시를 계약대로 한다.

## 관련 문서

- `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/contract.md`, `docs/spec-harness/implementations/F04-v5-product-catalog/upstream/openapi.yaml` — 목록 두 개의 매개변수와 응답
- `docs/spec-harness/implementations/F04-v5-product-catalog/architecture.md` — '바뀌는 것'의 `ProductListRequest`·`ProductRepository`·dto 행, '목록 흐름', '목록 쿼리'
- `docs/spec-harness/implementations/F04-v5-product-catalog/data-model.md` — '용어'의 검색용 이름·품절로 보인다
- `docs/spec-harness/implementations/F04-v5-product-catalog/adr.md` — ADR-L1(검색용 이름)
- 이전 phase 결과: `src/main/java/com/commerce/product/` 아래 `ProductService`·`ProductRules`·`Product`, `StockRepository.findQuantitiesByProductIds`
- `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F04-SCN-001 구매자 목록에 판매 중·품절 상품만, 상품마다 다섯 값, 로그인 없이 200 (F04-FR-001)
- F04-SCN-003 이름 어디에든 든 검색어로 찾고, 영문 대소문자·앞뒤 공백이 달라도 같은 결과 (F04-FR-002)
- F04-SCN-004 "%"·"_"는 그 글자로 찾는다 (F04-FR-002)
- F04-SCN-005 빈 검색어는 검색하지 않음, 다듬고 51자는 `data.keyword`로 거부, 50자는 받음 (F04-FR-002)
- F04-SCN-006 세 정렬의 순서와 같은 때 등록한 상품의 고정된 순서 (F04-FR-003)
- F04-SCN-007 45개면 20·20·5·빈 목록, 전체 45·페이지 3. 걸린 것이 없으면 빈 목록·0·0 (F04-FR-004)
- F04-SCN-008 검색·정렬·페이지를 함께 건 결과와 숨긴 상품을 세지 않음, 관리자 목록은 삭제한 것만 빠짐 (F04-FR-002, F04-FR-003, F04-FR-004)
- F04-SCN-009 개수 값을 실어도 20개 (F04-FR-004)
- F04-SCN-013 품절로 보이는지(목록) (F04-FR-006)
- F04-SCN-015 등록만 한 상품이 목록에 품절로 보인다 (F04-FR-006, F04-FR-008)
- F04-SCN-022 판매 중지로 바꾸면 구매자 목록에서 빠지고 관리자 목록에 `STOPPED`로 남으며, 되돌리면 다시 보인다. 상세는 다음 step (F04-FR-009, F04-FR-011)
- F04-SCN-024 관리자 목록에 세 판매 상태가 다 있고 삭제한 것은 없으며 상품마다 일곱 값, 검색·정렬·나눠 보기는 구매자 목록과 같다 (F04-FR-011)
- F04-SCN-026 관리자 목록이 토큰 없이 401, 운영자 아닌 회원 403, 틀린 매개변수여도 같다 (F04-FR-013)
- F04-SCN-028 같은 값 등록 둘이 관리자 목록에 둘 다 보인다 (F04-FR-008)
- F04-SCN-029 페이지를 빼면 1페이지, `0`·`-1`·`1.5`·`abc`·빈 값과 세 정렬 밖의 값은 거부 (F04-FR-003, F04-FR-004)
- P-SCN-004 64비트를 넘는 페이지 번호도 서버 오류 없이 빈 목록과 전체 수·페이지 수 (F04-SCN-007, F04-SCN-029)
- P-SCN-006 영문 대소문자만 무시하고 악센트·전각은 같게 보지 않으며 "ΩMEGA"는 "Ω"로 찾힌다 (F04-SCN-003)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법과 값·경계를 그대로 쓴다. 검색·정렬·나눠 보기는 MySQL에 기대므로 Testcontainers 통합 테스트로, 요청 값 검사와 권한 순서는 `@WebMvcTest`로 쓴다.
2. domain에 `ProductSort`를 만들고, `ProductRepository`에 `count`·`findPage`를 더하고 `findVisibleProducts`를 지운다. adapter는 `architecture.md` '목록 쿼리'대로 이스케이프와 앞뒤 `%`만 한다.
3. presentation에 `ProductListRequest`를 만들고 `ProductController` 목록과 `AdminProductController` 관리자 목록(`GET /admin/products`, `@RequireRole(ROLE_ADMIN)`)이 쓰게 한다.
4. `ProductService`에 구매자·관리자 목록을 `architecture.md` '목록 흐름'대로 만든다. 판매 상태 조건만 다르고 흐름은 하나로 둔다.
5. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F04-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 검색어를 adapter에서 소문자로 바꾸는 것. 이유: 검색용으로 바꾸는 규칙은 `ProductRules` 한 곳에 둔다.
- 하지 마라: 건너뛸 수를 `long`으로 먼저 계산하는 것. 이유: 64비트를 넘는 페이지 번호에서 넘친다. 상품 수와 견준 뒤에 `long`으로 바꾼다.
- 하지 마라: `size` 같은 매개변수를 읽어 개수를 바꾸는 것. 이유: 계약은 언제나 20개다.

## Acceptance Criteria

```bash
# expect: 1
grep -rq "findVisibleProducts" src/main/java
./gradlew test
./gradlew integrationTest
```
