# Step 3 — reject-refund-source

## 목표

승인 반려의 환불 호출 출처를 반려를 부른 흐름이 정한다. 회원 승인 요청에서 온 반려는 `MEMBER_REQUEST`로 서킷을 거치고, 결제 대사에서 온 반려는 `BATCH`로 배치용 클라이언트를 쓰며 서킷을 거치지 않는다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — FR-001, FR-002, FR-003, FR-008
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md` — SCN-002, SCN-005
- `docs/spec-harness/specs/member-refund-circuit/architecture.md` — "승인 반려의 출처 전달"
- `docs/spec-harness/specs/member-refund-circuit/adr.md` — ADR-L2
- `docs/conventions/testing.md`
- step 2의 `ExecuteRefundUseCase` 허락 흐름
- `src/main/java/com/commerce/payment/application/usecase/ClosePaymentUseCase.java`
- `src/main/java/com/commerce/payment/application/usecase/ConfirmApprovalUseCase.java`
- `src/main/java/com/commerce/payment/application/usecase/RequestApprovalUseCase.java`
- `src/main/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCase.java`
- `src/test/java/com/commerce/payment/application/usecase/RequestApprovalUseCaseCircuitIntegrationTest.java`, `ReconcilePaymentUseCaseIntegrationTest.java`

## 검증 대상

- SCN-002 서킷이 열려 있으면 회원 승인 요청 안의 승인 반려 환불을 결제사에 보내지 않고, 반려 응답은 지금과 같으며 환불은 READY·시도 번호 0으로 남는다 (FR-001, FR-002, FR-003, FR-008, SC-005) — 주문을 받을 수 없는 경우와 금액이 어긋난 경우
- SCN-005 결제 대사에서 일어난 승인 반려의 환불은 서킷이 열려 있어도 배치 출처로 결제사에 나간다 (FR-001, FR-008)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. SCN-002는 회원 승인 요청에서 시작해, 결제사 승인 호출이 나간 뒤 반려 환불을 보내기 전에 서킷이 열린 상황을 만든다(결제사 port mock이 승인을 돌려줄 때 서킷을 연다). SCN-005는 결제 대사에서 시작한다. 결제사 port가 어떤 출처로 불렸는지와 서킷 상태·결과 수를 확인한다.
2. `ClosePaymentUseCase`의 `rejectAmountMismatch`·`rejectOrderNotPayable`이 출처(`PgCallSource`)를 받아 환불 실행에 넘긴다. `sendRefund`의 "회원 요청 흐름 안이라" 설명을 두 흐름이 함께 쓴다는 사실에 맞게 고친다. `closeKeyMismatch`는 환불을 만들지 않아 바꾸지 않는다.
3. `ConfirmApprovalUseCase`의 `confirmApproved`·`confirmFromHistory`가 출처를 받아 반려에 넘긴다.
4. `RequestApprovalUseCase`는 `MEMBER_REQUEST`를, `ReconcilePaymentUseCase`는 `BATCH`를 넘긴다.
5. 바뀐 시그니처를 부르는 기존 테스트를 맞춘다.

## 주의사항

- 하지 마라: 출처를 결제 상태나 호출 스레드로 짐작하는 것. 이유: 같은 반려가 두 흐름에서 불리고, 어느 흐름인지는 부른 쪽만 안다.
- 하지 마라: 결제 대사의 승인 재요청(`GatewayClient`의 승인 호출) 출처를 함께 바꾸는 것. 이유: 서킷과 무관하고 이 spec의 범위 밖이다.
- 하지 마라: 반려 응답이나 반려 결제의 종결 코드를 바꾸는 것. 이유: 회원에게 나가는 계약이고 이 spec은 바꾸지 않는다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest batchTest
./gradlew concurrencyTest
```
