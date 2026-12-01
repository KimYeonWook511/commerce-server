# Step 3 — architecture-cancel

## 목표

`docs/architecture.md`의 주문 취소 설명에서 없는 메서드 `order.cancel()`을 실제 호출 순서로 바꾼다.

## 관련 문서

- `docs/spec-harness/specs/exception-docs-archunit/spec.md` — FR-006
- `src/main/java/com/commerce/order/application/service/CancelPaidOrderService.java` — 실제 호출 순서
- `src/main/java/com/commerce/order/domain/Order.java` — `checkCancellable`·`planCancellation`·`applyCancellation`

## 검증 대상

- SCN-007 주문 취소 설명 (FR-006)
- SCN-009 바뀐 파일의 범위 (SC-003)

## 구현 지시

1. 시나리오를 문서 글로 옮기는 것부터 한다. 주문 취소 설명의 `환불 의도 생성 + order.cancel() + 재고 복구`를 `Order.checkCancellable()` → `Order.planCancellation()` → 환불 의도 생성과 저장 → `Order.applyCancellation()` → 재고 복구의 순서로 바꾼다.
2. 그 문장의 다른 부분은 바꾸지 않는다. 다른 부분이 틀렸으면 고치지 말고 보고에 적는다.

## 주의사항

- 하지 마라: 다른 문장이나 문서를 고치지 마라. 이유: 이 작업의 범위 밖이다.
- 하지 마라: 순서를 바꿔 적지 마라. 이유: `applyCancellation`은 저장한 환불의 ID를 받아 환불 저장이 먼저여야 한다.

## Acceptance Criteria

AC의 expect 값은 바로 다음 명령의 종료 코드다. 1이면 일치하는 줄이 없어야 하고, 없는 명령은 0이어야 한다.

```bash
# expect: 1
grep -nF 'order.cancel()' docs/architecture.md
grep -nF 'checkCancellable' docs/architecture.md
grep -nF 'planCancellation' docs/architecture.md
grep -nE 'checkCancellable.*planCancellation.*환불 의도 생성과 저장.*applyCancellation.*재고 복구' docs/architecture.md
test -z "$(git diff --name-only origin/develop -- . ':!docs/conventions/exception.md' ':!docs/adr/README.md' ':!docs/architecture.md' ':!docs/spec-harness')"
```
