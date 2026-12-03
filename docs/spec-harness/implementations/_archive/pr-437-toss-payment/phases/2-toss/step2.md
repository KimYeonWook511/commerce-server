# Step 2 — payment-model

## 목표

V18 마이그레이션으로 네이버페이 행을 지우고 결제 컬럼을 토스에 맞추며, `Payment`의 이름·필드·전이 메서드·종결 코드와 결제 도메인 정책·값을 설계대로 둔다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/db-schema.md`
- `docs/spec-harness/implementations/toss-payment/data-model.md` 전체
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L5, ADR-L7, ADR-L9
- `docs/conventions/persistence.md`
- `docs/conventions/package-structure.md`
- `docs/conventions/testing.md` '컨테이너 — TestcontainersSupport'

## 검증 대상

- P-SCN-005 이름을 바꾸는 마이그레이션 뒤 기존 결제 키가 `pg_payment_key`에 있고 네이버페이 행이 없다 (P-FR-001, P-FR-002)
- P-SCN-007 중 단위: 받아들이지 않음이 된 시도에 그 승인의 결제 키가 저장된다. 통합: 실패 전이가 `closeDetail`에 담는 가장 긴 값도 잘리지 않고 커밋된다 (P-FR-004)
- P-SCN-017 중 단위: `PgApproval` 팩토리가 금액 0 이하나 빈 번호·키를 거부한다 (P-FR-009)
- P-SCN-019 중 단위: `Payment.failByLookup`의 거절 사유 (F01-FR-013)
- F01-SCN-027 중 단위: 전이 메서드의 결제 번호 대조와 `belongsTo`, 전이마다 바꾸지 않았다는 값을 돌려주는 상태 (F01-FR-014)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `db-schema.md` 'V18'을 순서대로 Flyway 스크립트로 쓴다. 끝에서 센 지운 enum 값과 바꾼 값이 남은 행이 0이 아니면 마이그레이션이 실패한다. 확인은 전용 컨테이너를 V17까지 올리고 데이터를 넣은 뒤 V18을 돌린다(`db-schema.md` '검증').
3. `Payment` 필드: `paymentKey`→`paymentNumber`, `pgPaymentId`(64)→`pgPaymentKey`(200), `lastRequestedAt`→`approvalRequestedAt`, `attemptSeq` 삭제, `failureReason`(510)·`rejectedWithoutReason` 추가. 코드 전체에서 이름을 함께 바꾼다. `PaymentPg`는 `TOSSPAYMENTS` 하나다.
4. 전이 메서드는 `data-model.md` 'Aggregate'의 `transitions`대로 두고 `removed_methods`를 지운다. 전이마다 바꾸지 않고 거짓이나 빈 값을 돌려주는 상태는 `transitions` 줄대로이고(`tryExpire`·`reject`·결제사 답을 반영하는 전이 넷), 그 밖의 상태에서 할 수 없으면 `PaymentException(PAYMENT_STATUS_TRANSITION_NOT_ALLOWED)`을 던진다(`transition_rejection`). 줄마다 그 경계를 단위 테스트로 본다. `reject`는 바꿨으면 돌려줄 금액만큼의 환불을 만들어 돌려준다. `succeed`·`reject`는 드러난 승인의 결제 번호가 이 시도의 것이 아니면, `failByRevealedOther`는 이 시도의 것이면 예외로 거부하고, 판단은 `isApprovalOf` 하나로 한다. 셋 다 단위 테스트로 본다. 이 시도가 그 주문의 것인지는 `belongsTo(orderId)`가 보고, 네 전이의 거짓 반환과 함께 단위 테스트로 본다. `failureReason`은 전이 메서드 안에서만 담거나 비운다('거절 사유를 정하는 법').
5. `PaymentCloseCode`를 '종결 코드' 표대로 둔다(`ORDER_NOT_PAYABLE`→`ORDER_NOT_INIT`, `PG_UNAVAILABLE`·`UNCONFIRMED_CLOSED`·`SESSION_TIMEOUT` 삭제). 환불 사유도 같이 맞춘다.
6. 도메인 값과 정책을 둔다: `PgApproval`(정적 팩토리가 금액 1 이상·번호·키 있음을 검사), `PgLookupAnswer`(`canceledAfterApproval` 포함)·`PgLookupOutcome`·`PgLookupAction`, `PgLookupVerdict`('다시 확인한 답으로 정하는 규칙' 표), `ApprovalAcceptance`와 `ApprovalDecision`('받아들일 수 있는 승인 판정'), `ApprovalRequestPolicy`('요청을 받을 때 판정'), `Payment.visibleState`와 `VisibleState`('바깥에 보이는 상태'). 각 정책의 표를 줄마다 단위 테스트로 옮긴다. 10분 규칙은 정확히 10분과 그 전후를 본다.
7. 이 이름·전이를 쓰던 서비스와 테스트를 새 메서드로 고친다. `PaymentService.reject`를 지우면서 그 결과 타입 `RejectionResult`·`RejectionAnomaly`도 지운다. 받아들이지 않음 전이와 환불 접수는 step 4의 `PaymentApprovalService`만 부른다. 승인·다시 확인 흐름은 다음 step들이 만든다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: `pg_payment_key`에 유일 제약이나 인덱스를 두지 마라. 이유: 클라이언트가 보낸 값을 검증 전에 담으므로 남의 키를 먼저 실어 정당한 승인을 막을 수 있다.
- 하지 마라: usecase나 tx 서비스가 시도 상태로 따로 분기하게 하지 마라. 이유: 판정은 도메인 정책과 전이 메서드가 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
ls src/main/resources/db/migration | grep -q '^V18__'
# expect: 1
grep -rnwE 'attemptSeq|pgPaymentId|lastRequestedAt' src/main/java
# expect: 1
grep -rnE 'NAVERPAY|SESSION_TIMEOUT|UNCONFIRMED_CLOSED' src/main/java
```
