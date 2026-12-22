# Step 3 — admin-product-delete-and-overlap

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

상품 삭제가 계약의 응답을 따르고, 같은 상품의 수정·삭제가 겹쳐도 결과가 하나로 정해지는 것을 실제 잠금으로 확인한다.

## 관련 문서

- `docs/spec-harness/implementations/F04-v5-product-catalog/architecture.md` — '등록·수정·삭제 흐름', '예외 및 실패 처리'
- `docs/spec-harness/implementations/F04-v5-product-catalog/adr.md` — ADR-L2(수정·삭제의 비관 락)
- `docs/spec-harness/implementations/F04-v5-product-catalog/verification.md` — 머리의 '동시성' 방법
- `docs/conventions/testing.md` — '동시성 테스트 작성 규칙'의 결정론적 제어 패턴
- 이전 step 결과: `src/main/java/com/commerce/product/application/service/ProductService.java`, `src/main/java/com/commerce/product/presentation/http/AdminProductController.java`
- `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F04-SCN-023 삭제 뒤 관리자 상세와 구매자 목록·상세에 보이지 않고, 다시 수정·삭제하면 `PRODUCT_NOT_FOUND`, 삭제 전 주문의 주문 상세에 상품 이름이 온다. 삭제 응답의 `data`는 `null` (F04-FR-010)
- F04-SCN-026 삭제가 토큰 없이 401, 운영자 아닌 회원 403, 없는 번호여도 같다 (F04-FR-013)
- F04-SCN-027 수정→수정은 뒤 수정의 값이 모두 남고, 삭제→수정은 수정이 `PRODUCT_NOT_FOUND`, 수정→삭제는 둘 다 성공하고 삭제된 채다 (F04-FR-009, F04-FR-010)
- F04-SCN-028 삭제→삭제는 앞선 삭제가 200, 뒤 삭제가 `PRODUCT_NOT_FOUND` (F04-FR-010)
- P-SCN-001 수정이 상품을 읽은 직후 멈춘 동안 삭제를 보내도, 수정을 이은 뒤 상품은 삭제된 채이고 구매자에게 다시 보이지 않는다 (F04-SCN-027)
- P-SCN-005 경로 상품 번호가 64비트를 넘으면 삭제가 `PRODUCT_NOT_FOUND` (F04-SCN-011)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법과 값·경계를 그대로 쓴다. 겹침은 `concurrency` 태그 테스트로, 실제 `ProductService`·DB·잠금을 쓰고 순서만 통제한다. 앞선 요청은 상품을 읽은 직후 멈추고, 뒤 요청이 끝났거나 잠금을 기다리기 시작한 것을 확인한 뒤 앞선 요청을 잇는다. 잠금 대기는 MySQL의 잠금 대기 정보(`performance_schema.data_lock_waits`)에 그 대기가 보일 때까지 기다려 확인한다. 정한 시간 안에 뒤 요청이 끝나지도 않고 대기도 보이지 않으면 테스트를 실패시킨다. 요청을 보낸 것만 확인하고 잇지 않는다. `data_lock_waits`는 `TestcontainersSupport`의 `test` 계정으로 읽지 못할 수 있으니 같은 공유 컨테이너에 root 계정으로 따로 연결해 읽는다. 전용 컨테이너를 띄우지 않는다(`testing.md` 'TestSupport 사용 규칙'). 그래도 읽을 수 없으면 `status: blocked`로 끝낸다.
2. 삭제 API가 `data: null`로 답하게 하고 `AdminProductDeleteResult`를 지운다. 경로 상품 번호를 `ProductIdPath`로 읽는다.
3. 수정·삭제가 이전 step의 잠금 읽기를 쓰는지 겹침 테스트로 확인한다.
4. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F04-v5-product-catalog/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F04-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 겹침을 `Thread.sleep`이나 운에 맡긴 동시 실행으로 확인하는 것. 이유: 잠금이 빠져도 통과할 수 있다(`testing.md` '금지').
- 하지 마라: 서비스의 분기 결과나 저장소 응답을 stub으로 정하는 것. 이유: 겹침이 일어나는 곳을 가리면 확인이 무의미하다. 순서만 통제한다.
- 하지 마라: 삭제한 상품을 되돌리는 경로를 만드는 것. 이유: 계약이 범위에서 뺐다.

## Acceptance Criteria

```bash
# expect: 1
test -f src/main/java/com/commerce/product/application/dto/AdminProductDeleteResult.java
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
