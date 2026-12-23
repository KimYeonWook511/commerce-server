# Step 4 — load-test-script

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

인기 상품 주문 부하 측정 스크립트를 지금의 주문 생성 계약에 맞춘다.

## 관련 문서

- `docs/spec-harness/implementations/F05-v4.1-admin-stock/architecture.md` — '부하 측정 스크립트'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/verification.md` — P-SCN-018
- `load-test/README.md`, `load-test/scenarios/popular-product-order/README.md` — 측정 절차와 시나리오 설명
- `load-test/lib/popular-order.js`, `load-test/scenarios/popular-product-order/seed.sql`, `load-test/scenarios/popular-product-order/verify.sql`
- `src/main/resources/db/migration/V22__add_order_source_and_in_progress_slot.sql` — 진행 중 자리
- `docs/api-spec.md`의 주문 생성 — 필수 값과 품절 응답 코드
- `docs/conventions/exception.md` — '공통 처리를 먼저 고른다'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- P-SCN-018 이력 저장을 더하기 전과 후의 처리 속도를 같은 조건에서 측정한다 (P-FR-004). 이 step은 스크립트만 고치고, 측정과 결과 기록은 phase가 끝난 뒤 메인 세션이 한다

## 구현 지시

1. `load-test/lib/popular-order.js`의 주문 요청에 본 금액(`expectedAmount`)과 주문 경로 `DIRECT`를 싣는다. 본 금액은 시드가 넣은 상품 가격과 같아야 하므로 상품 목록 응답의 가격을 쓴다. 품절 응답 코드를 `ORDER_OUT_OF_STOCK`으로 바꾼다.
2. `load-test/scenarios/popular-product-order/seed.sql`에 주문을 넣을 때 진행 중 자리(`in_progress_member_id`)를 비우는 트리거를 더한다. 측정용 DB에만 만든다는 것과, 회원 1,000명이 돌아가며 주문해 두 번째 주문이 거부되지 않게 하려는 것임을 주석으로 적는다.
3. 이 변경으로 틀리게 된 문장이 `load-test/scenarios/popular-product-order/README.md`에 있으면 고친다.
4. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F05-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `load-test/results/`의 기존 결과 파일을 고치는 것. 이유: 그때의 코드로 잰 기록이다.
- 하지 마라: `load-test/lib/payment.js`와 결제까지 가는 시나리오를 고치는 것. 이유: 이 작업의 범위가 아니다. `popular-product-payment`의 `seed.sql`은 이 시드를 가리키는 심볼릭 링크라 트리거가 함께 들어가지만, 그 시나리오는 따로 고쳐야 돌아간다.
- 하지 마라: 부하 측정을 실행하거나 컨테이너를 띄우는 것. 이유: 메인 세션이 이력 저장을 더하기 전과 후의 jar로 한 번에 잰다.

## Acceptance Criteria

```bash
k6 inspect load-test/scenarios/popular-product-order/scenario.js
grep -q "ORDER_OUT_OF_STOCK" load-test/lib/popular-order.js
grep -q "DIRECT" load-test/lib/popular-order.js
grep -q "expectedAmount" load-test/lib/popular-order.js
grep -qi "CREATE TRIGGER" load-test/scenarios/popular-product-order/seed.sql
# expect: 1
grep -q "STOCK-409" load-test/lib/popular-order.js
```
