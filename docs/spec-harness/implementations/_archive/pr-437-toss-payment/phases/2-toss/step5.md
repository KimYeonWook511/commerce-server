# Step 5 — notify-and-order-view

## 목표

결제 통지 배치를 승인 요청 시각으로 재고, 주문 목록·상세의 결제 상태가 바깥에 보이는 상태를 쓰게 한다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L10
- `docs/spec-harness/implementations/toss-payment/architecture.md` '주문 목록·상세의 결제 상태', '다시 확인 흐름'의 1시간 안 확정 근거
- `docs/spec-harness/implementations/toss-payment/data-model.md` '주문 결제 가능 판정', '바깥에 보이는 상태'

## 검증 대상

- P-SCN-018 승인 요청 시각부터 1시간이 넘은 확인 중 시도만 결제 통지 배치가 알린다 (P-FR-009)
- P-SCN-015 취소된 주문에 남은 결제 대기는 응답·결제 상태 조회·주문 목록·상세에 중단으로 보이고 승인 요청은 `ORDER_NOT_PAYABLE`을 받는다 (P-FR-006)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `PaymentPostProcessPolicy`의 결제 통지 기준을 승인 요청 시각(`approvalRequestedAt`)으로 바꾼다. 결제창을 연 지는 오래됐어도 승인 요청 뒤 1시간이 안 된 시도는 알리지 않는다. 시계를 돌려 경계를 본다.
3. `OrderQueryService`가 주문마다 `isUnpayable`을 구해 `OrderPaymentReader`에 넘기고, adapter가 마지막 시도의 `visibleState`로 결제 상태를 만든다. 마지막 시도가 READY일 때 `hasPendingPayment`는 거짓이다. 결제 쪽을 따로 읽지 않고, 구한 `isUnpayable`을 다른 표시에 쓰지 않는다.
4. 결제 시작과 주문 만료가 겹쳐 취소된 주문에 READY가 남는 경우를 `concurrency` 태그로 만들고, 그 뒤의 같은 키 결제 시작·승인 요청·결제 상태 조회·주문 목록·상세를 본다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 주문 목록·상세의 다른 표시(주문 상태 등)를 바꾸지 마라. 이유: 이번에 맞추는 것은 결제 상태뿐이다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
