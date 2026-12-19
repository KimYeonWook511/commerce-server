# Step 2 — order-history-snapshot

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문 목록·상세의 응답 하나가 같은 때의 값이라는 것을, 쓰기 커밋이 한 응답의 두 읽기 사이에 반드시 끼는 동시성 테스트로 확인한다. step 1의 조회 코드가 이를 이미 만족해야 하며, 어긋나면 조회 코드를 고친다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F08-v5-order-history/verification.md` — F08-SCN-027·028의 확인 방법
- `docs/spec-harness/implementations/F08-v5-order-history/upstream/scenarios.md`·`docs/spec-harness/implementations/F08-v5-order-history/upstream/contract.md` — 두 시나리오와 '반영 지연'(읽기만)
- `docs/spec-harness/implementations/F08-v5-order-history/adr.md` — ADR-L2
- `docs/spec-harness/implementations/F08-v5-order-history/architecture.md` — '목록 흐름'(1단계와 4단계가 port 호출), '주문 상세 흐름'
- `src/main/java/com/commerce/order/application/service/CancelPaidOrderService.java`, `src/main/java/com/commerce/payment/application/service/PaymentApprovalService.java` — 겹칠 쓰기
- `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳
- `docs/conventions/testing.md` — 동시성 테스트와 결정론적 제어 패턴

## 검증 대상

- F08-SCN-027 취소와 조회가 겹쳐도 응답마다 취소된 수량과 취소 환불이 같은 때의 값이다 (F08-FR-008)
- F08-SCN-028 받아들이지 않음 확정과 조회가 겹쳐도 응답마다 구분과 불성립 환불이 같은 때의 값이다 (F08-FR-008)

## 구현 지시

1. 두 시나리오를 먼저 동시성 테스트로 옮긴다(`./gradlew concurrencyTest`, 실제 DB와 실제 트랜잭션). `verification.md`의 방식 그대로다: 결제 사실을 읽는 port(`OrderHistoryPaymentReader`)를 테스트에서 감싸 진짜 adapter에 넘기되, 결제 사실 읽기 직전에 멈춘다. 목록은 port의 두 번째 호출(목록 흐름 4단계) 앞, 상세는 첫 결제 사실 읽기 앞이다. 멈춘 사이 다른 스레드에서 일부 취소(F08-SCN-027)나 확인 중인 시도의 받아들이지 않음 확정(F08-SCN-028)을 커밋하고, 커밋이 끝난 뒤 조회를 이어 간다. 멈춤 도달·재개·스레드 종료를 기다릴 때마다 상한을 두어 넘으면 실패시키고, 조회 스레드가 멈춤 자리에 닿았고 신호로 다시 움직였는지를 단언한다(`src/test/java/com/commerce/order/application/service/concurrency/ExpireOrderServiceConcurrencyTest.java`의 `Pause`).
2. F08-SCN-027은 응답의 취소된 수량과 취소 환불이 둘 다 취소 전 값인지, F08-SCN-028은 구분과 불성립 환불이 둘 다 확정 전 값인지 본다. 목록과 상세 모두 한다. 이어서 다음 조회가 쓰기 뒤 값을 보이는지도 본다.
3. 테스트가 실패하면 step 1의 조회가 한 트랜잭션·한 스냅샷에서 읽도록 조회 코드를 고친다. 쓰는 쪽 코드는 바꾸지 않는다.
4. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 멈출 때(`status: blocked`)도 그 절을 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `Thread.sleep`이나 반복 조회로 겹침을 우연에 맡기는 것. 이유: 쓰기가 두 읽기 사이에 끼지 않으면 깨진 구현도 통과한다(`verification.md`).
- 하지 마라: port 응답을 테스트가 꾸며 내는 것. 이유: 감싸기는 순서만 정하고 값은 진짜 adapter가 DB에서 읽어야 한다(`docs/conventions/testing.md`).
- 하지 마라: 취소·결제 확정 쪽 트랜잭션이나 잠금을 바꾸는 것. 이유: 이 작업은 읽는 쪽만 맞춘다(ADR-L2).
- 하지 마라: 코드·테스트 이름·주석에 spec ID를 남기는 것. 이유: `CLAUDE.md` 핵심 규칙 4.
- 하지 마라: `docs/spec-harness/implementations/F08-v5-order-history/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
