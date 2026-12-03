# Step 3 — order-payment-deadline

## 목표

결제 대기를 시도의 나이로 끝내던 `ExpirePaymentUseCase`를 지우고, 주문의 결제 기한 정책 `OrderPaymentDeadline`과 `Order.isUnpayable`을 둔다. 주문 만료 배치가 이 정책으로 대상을 고르고 그 주문의 결제 대기를 같은 트랜잭션에서 중단으로 끝낸다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L8
- `docs/spec-harness/implementations/toss-payment/data-model.md` '주문 결제 가능 판정'
- `docs/conventions/package-structure.md`

## 검증 대상

- P-SCN-009 결제할 수 있는 주문의 결제 대기는 시도의 나이로 끝나지 않고, 주문 만료 배치가 만료 시점이 지난 주문의 결제 대기를 중단으로 끝내며, 만료 시점과 같은 시각의 주문은 이미 결제할 수 없다 (P-FR-006)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `order/domain/`에 `OrderPaymentDeadline`(결제 기한 `order.expiration.minutes`, 기본 60분)을 두고 `expiresAt(createdAt)`을 준다. 이 클래스에는 Spring annotation을 붙이지 않고, `order/application/config`가 설정을 읽어 bean으로 등록한다. 만료 시점 계산이 이 정책 밖에 따로 있지 않게 주문 만료 배치의 기준 시각도 이 정책에서 얻는다.
3. `Order.isUnpayable(LocalDateTime now, OrderPaymentDeadline deadline, boolean hasPendingPayment)`를 둔다. 참은 CANCELED 주문, 또는 `now`가 만료 시점이거나 그 뒤이고 확인 중인 시도가 없는 INIT 주문이다. PAID는 거짓이다. 경계(만료 시점 1초 전·같은 시각·뒤)를 단위 테스트로 본다.
4. `ExpireOrderService`가 대상 주문마다 READY 시도가 있든 없든, 그 주문의 활성 시도가 확인 중(IN_PROGRESS·UNKNOWN)인지로 `hasPendingPayment`를 구해 먼저 `isUnpayable`로 다시 확인하게 한다. 거짓이면 시도와 주문을 바꾸지 않는다. READY 없이 확인 중 시도만 있는 만료 주문이 취소되지 않는지 통합 테스트로 본다. 주문 만료가 그 주문의 READY 시도를 같은 트랜잭션에서 중단(`ORDER_EXPIRED`)으로 끝내는 지금 동작은 그대로 둔다.
5. `ExpirePaymentUseCase`와 그 스케줄, 그것만 부르던 `PaymentService.expire(id)`, `PaymentPostProcessPolicy`의 결제 대기 만료 기준(`expireThreshold`·`createdBeforeForExpire`)과 그 설정 키를 지운다. `SESSION_TIMEOUT` 종결 코드는 다음 phase의 마이그레이션이 지우므로 여기서는 쓰는 곳만 없앤다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 결제 쿼리에서 주문 테이블을 조인하지 마라. 이유: 결제가 주문을 읽을 때는 주문 리포지토리에 묻는다(`spec.md` Clarifications).
- 하지 마라: `Order.checkPayable`을 아직 지우지 마라. 이유: 결제 시작이 다음 step에서 `PaymentStartPolicy`로 옮겨 간 뒤 지운다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
# expect: 1
test -e src/main/java/com/commerce/payment/application/usecase/ExpirePaymentUseCase.java
```
