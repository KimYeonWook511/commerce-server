# Step 2 — cart-amount-64bit

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

장바구니 조회 응답의 줄 금액과 합계를 `long`으로 넓혀, 가격 × 수량과 그 합이 `int` 상한을 넘어도 그대로 나오게 한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/spec.md` — P-FR-004
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/verification.md` — P-SCN-009
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/data-model.md` — '넓히는 금액'의 품목 하나의 금액·장바구니 합계, '금액을 다루는 규칙'
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳
- `docs/conventions/testing.md`

## 검증 대상

- P-SCN-009 1,000만 원짜리 상품 세 종류를 99개씩 담은 장바구니의 합계가 2,970,000,000이고, 2,200만 원짜리 상품 99개의 줄 금액이 2,178,000,000이다 (P-FR-004)
- 기존 동작 유지: 기존 장바구니 테스트가 그대로 통과한다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오의 값을 그대로 쓰고 기존 장바구니 테스트 구조에 맞춰 둔다.
2. 장바구니 조회의 줄 금액(`CartItemResult.lineAmount`)과 합계(`CartResult.totalAmount`)를 `long`으로 넓힌다. 줄 금액은 가격 × 수량을 `long`으로 곱하고, 합계는 `long`으로 더한다. 판매 중지 상품처럼 줄 금액이 빠지는 경우의 지금 동작은 그대로 둔다.
3. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F07-v7-order-amount-64bit/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 상품 가격이나 장바구니 수량의 타입·검사를 바꾸는 것. 이유: 이번 범위 밖이다(상품 가격 상한은 이슈 #480).
- 하지 마라: 코드·테스트 이름·주석에 `P-SCN-…`·`P-FR-…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙').
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-amount-64bit/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
