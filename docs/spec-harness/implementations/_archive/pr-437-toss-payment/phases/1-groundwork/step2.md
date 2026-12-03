# Step 2 — refund-intake-only

## 목표

환불을 결제사로 보내는 코드와 배치, READY 뒤로 옮기는 전이를 지우고, 환불 통지 배치가 접수 뒤 1시간이 넘은 READY 환불도 알리게 한다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L2
- `docs/spec-harness/implementations/toss-payment/architecture.md` '환불'
- `docs/spec-harness/implementations/toss-payment/data-model.md` 'Aggregate'의 Refund

## 검증 대상

- P-SCN-012 접수된 지 1시간이 넘도록 보내지 않은 환불은 환불 통지 배치가 알리고, 1시간이 안 된 것은 알리지 않는다 (P-FR-008)
- 기존 동작 유지: 구매자 주문 취소와 받아들이지 않은 승인이 환불을 READY로 접수한다 (P-FR-003)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. 지운다: `ExecuteRefundUseCase`, `DispatchRefundUseCase`, `ReconcileRefundUseCase`와 그 스케줄, 결제사 port의 `refund` 메서드와 `PgRefundResult`, 네이버페이 어댑터의 취소 코드, `RefundService`의 READY 뒤 전이 일곱 메서드, `Refund`의 같은 전이, `Payment.recordRefundSuccess`, ArchUnit 규칙 `refundSuccessIsRecordedOnlyWhereTheRefundTransitions`. 이들만 쓰던 설정 키와 테스트도 함께 지운다.
3. 주문 취소와 받아들이지 않은 승인에서 커밋 뒤 환불을 보내던 호출을 지운다. 환불 행·상태 값·돌려줄 금액·환불 사유처럼 접수에 필요한 것은 남긴다.
4. 환불 통지 배치(`NotifyRefundUseCase`)가 접수 시각부터 1시간이 넘도록 READY인 환불도 운영자에게 알리게 한다. 경계는 시계를 돌려 1시간 전후로 확인한다.
5. `tbl_refund`의 DDL은 바꾸지 않는다. 보내는 데 쓰던 컬럼은 접수할 때 지금처럼 채운다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 결제사 port의 승인·이력 조회 메서드와 네이버페이 승인 흐름을 지우지 마라. 이유: 이 phase는 네이버페이 결제가 그대로 동작해야 하고, 승인 흐름은 다음 phase가 바꾼다.
- 하지 마라: 환불 상태 값(`IN_PROGRESS`·`UNKNOWN`·`SUCCEEDED`·`MANUAL_REVIEW`)을 지우지 마라. 이유: F02가 보내는 코드를 새로 만들 때 쓴다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
# expect: 1
test -e src/main/java/com/commerce/payment/application/usecase/ExecuteRefundUseCase.java
# expect: 1
test -e src/main/java/com/commerce/payment/application/usecase/DispatchRefundUseCase.java
# expect: 1
test -e src/main/java/com/commerce/payment/application/usecase/ReconcileRefundUseCase.java
# expect: 1
grep -rn 'recordRefundSuccess' src/main/java
```
