# Step 1 — v19-refund-member-key

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

V19 마이그레이션을 더하고, 환불이 회원 번호를 담아 `(회원 번호, 취소 멱등 키)`로 겹치지 않게 한다. 취소 내역은 품목을 골랐는지를 남긴다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/db-schema.md` — V19의 컬럼·제약·인덱스와 되돌리기
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — 'Refund 필드', '생성 불변식', '주문 취소 요청 대조'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L7
- `docs/conventions/persistence.md`·`docs/conventions/testing.md` — 마이그레이션과 그 검증

## 검증 대상

- P-SCN-014 같은 회원의 두 결제에 같은 사유의 시스템 환불은 둘 다 접수되고, 회원 취소는 같은 회원 안에서 취소 멱등 키가 겹치면 DB 제약이 막으며, 마이그레이션이 빈 DB와 지금 스키마 위에서 적용된다 (P-FR-010)
- P-SCN-004 중 "길이가 다른 환불 키는 `Refund.open`이 거부한다" (P-FR-003). 나머지 가르기는 phase `2-toss-cancel`이 본다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `src/main/resources/db/migration/V19__…sql`을 `docs/spec-harness/implementations/F02-v6-payment-refund/db-schema.md` 'V19'대로 만든다. `tbl_refund`의 다섯 컬럼과 `uk_refund_member_idempotency`, `tbl_order_item_cancellation.items_selected`다. 이 step에서 쓰지 않는 컬럼도 V19에 함께 넣는다.
3. `Refund`에 회원 번호를 매핑하고, `Refund.open`이 회원 번호를 받아 회원 취소는 채우고 시스템 환불은 비운다. 환불 키 길이 검사와 회원 번호 검사를 `Refund.open` 한 곳에서 한다. `Payment.openRefund` 시그니처도 바꾸고, ArchUnit의 "환불 사건은 결제의 도메인 메서드로만 열린다" 규칙의 시그니처를 함께 고친다.
4. "품목을 골랐는지"는 `Order.planCancellation`이 요청 줄로 정해 `OrderCancelPlan`에 싣고, `Order.applyCancellation`이 모든 취소 줄에 쓴다. `OrderItemCancellation.of`는 그 값만 받는다. 본문이 없거나 빈 목록이면 "고르지 않음"이다(`docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '주문 취소 요청 대조').
5. `RefundRepositoryAdapter`가 `uk_refund_member_idempotency` 위반도 `DuplicateRefundRequestException`으로 바꾼다(제약 이름 대조).
6. 마이그레이션 검증은 V18까지 적용한 DB에 V19를 거는 것과 빈 DB에 전부 거는 것 둘 다 본다. 전용 컨테이너를 쓰는 것은 `docs/conventions/testing.md`가 허용한 예외다.
7. `Refund.open`을 쓰는 기존 흐름(결제 대사의 시스템 환불 등)을 덮는 batch·concurrency 테스트도 통과해야 한다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 기존 마이그레이션 파일을 고치는 것. 이유: 이미 적용된 스크립트를 바꾸면 Flyway 검증이 깨진다.
- 하지 마라: V19에서 enum 컬럼 길이를 줄이는 것. 이유: `docs/conventions/persistence.md`가 막는다.
- 하지 마라: `payment/domain`·`order/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다. 도메인은 에러 로그 대상인 결과를 값으로 돌려주고, 받은 서비스나 usecase가 남긴다.
- 하지 마라: `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `GlobalExceptionHandler`·`CommonErrorCode`와 회원(member) 도메인을 고치는 것. 이유: 설계가 바꾸지 않기로 했고 이번 범위 밖이다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
