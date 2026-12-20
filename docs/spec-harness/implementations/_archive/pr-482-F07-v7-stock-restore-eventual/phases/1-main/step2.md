# Step 2 — duplicate-consume-restores-once

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

같은 재고 복구 메시지를 두 번 또는 동시에 소비해도 재고가 품목마다 주문 수량만큼 한 번만 느는 것을 실제 DB로 확인한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/verification.md` — 머리말과 플랫폼 시나리오
- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/architecture.md` — 예외 및 실패 처리 표
- `src/main/java/com/commerce/outbox/stock/application/service/StockRestoreOutboxConsumeService.java` — 처리 기록 확인·저장과 재고 증가
- `src/main/java/com/commerce/outbox/domain/ProcessedEvent.java` — 처리 기록 엔티티, `(event_id, consumer_type)` 유일 키
- `src/main/java/com/commerce/outbox/infrastructure/persistence/` — 처리 기록 저장소 구현
- `src/test/java/com/commerce/order/application/service/concurrency/` — 이 저장소의 동시성 테스트 구조
- `docs/conventions/testing.md` — 동시성 테스트와 태그 규칙

## 검증 대상

- P-SCN-005 같은 메시지를 두 번 또는 동시에 소비해도 재고는 한 번만 는다 (P-FR-003, F07-SCN-022)
- PR #476에서 만든 기존 테스트가 F07-SCN-022·025·026·027·036·046을 확인하고, 그대로 통과한다 (F07-FR-012). `integrationTest`와 `concurrencyTest`가 돌린다

## 구현 지시

1. 위 시나리오를 먼저 테스트로 옮긴다. 같은 이벤트 식별자의 재고 복구를 차례로 두 번 소비한 경우와 여러 스레드에서 동시에 소비한 경우 모두, 품목마다 재고가 주문 수량만큼 한 번만 늘고 처리 기록이 하나인지 실제 DB로 확인한다. 동시 소비는 두 순서를 모두 만든다(`docs/conventions/testing.md` '결정론적 제어 패턴').
   - 늦은 쪽이 앞쪽 커밋 뒤에 처리 기록을 확인해 건너뛰는 순서
   - 두 쪽이 모두 처리 기록이 없다고 확인한 뒤 저장해 늦은 쪽이 유일 키에 막히는 순서. 처리 기록 저장소를 실제 메서드를 부르는 spy로 감싸고 latch로 순서만 통제한다. 늦은 쪽이 예외로 끝나는 것은 허용하되 재고가 더 늘지 않아야 한다
2. 이 테스트가 실패하면 테스트가 아니라 소비 흐름의 결함이다. 고치지 말고 developer 응답의 `status`를 `blocked`로 해서 끝내고 실패 내용을 보고한다.
3. spec에 적지 않은 예외를 만나 공통 처리로 두었으면 `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 저장소나 소비 서비스를 mock으로 바꿔 확인하는 것. 이유: 유일 키와 잠금의 실제 거동을 재현하지 못해 경합 결함을 놓친다. 실제 메서드를 부르고 순서만 통제하는 spy는 mock이 아니다.
- 하지 마라: `StockRestoreOutboxConsumeService`·`IncreaseStockService`의 동작을 바꾸는 것. 이유: 이 step은 지금의 보장을 확인만 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-FR-…`·`F07-SC-…`·`F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: `CLAUDE.md` '핵심 규칙'.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
# expect: 1
grep -rqE "(F[0-9]{2}-(FR|SC|SCN)|P-(FR|SCN)|ADR-L)-?[0-9]" src
```
