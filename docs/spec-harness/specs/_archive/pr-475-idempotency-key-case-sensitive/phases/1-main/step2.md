# Step 2 — case-only-different-keys-are-different-requests

## 목표

같은 회원이 대소문자·악센트만 다른 두 멱등 키로 보낸 주문 생성·결제 시작·주문 취소가 서로 다른 요청으로 처리되고, 같은 키 재요청과 처리 중 409는 그대로라는 것을 실제 MySQL 통합 테스트로 확인한다.

## 관련 문서

- `docs/spec-harness/specs/idempotency-key-case-sensitive/spec.md`
- `docs/spec-harness/specs/idempotency-key-case-sensitive/scenarios.md`
- `docs/spec-harness/specs/idempotency-key-case-sensitive/plan.md` — 애플리케이션 코드를 바꾸지 않는 이유
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/order/application/usecase/CreateOrderUseCase.java`, `src/main/java/com/commerce/order/infrastructure/cache/RedisOrderIdempotencyStore.java`
- `src/main/java/com/commerce/payment/application/usecase/StartPaymentUseCase.java`
- `src/main/java/com/commerce/order/application/usecase/CancelOrderUseCase.java`, `src/main/java/com/commerce/order/application/service/CancelPaidOrderService.java`
- `src/test/java/com/commerce/order/application/usecase/OrderCreateUseCaseIdempotencyTest.java` — 같은 키 재요청과 Redis 장애 경로의 기존 테스트
- `src/test/java/com/commerce/order/application/usecase/OrderCreateUseCaseConcurrencyTest.java` — 같은 키 동시 요청의 기존 테스트
- `src/test/java/com/commerce/payment/application/usecase/StartPaymentUseCaseIntegrationTest.java`
- `src/test/java/com/commerce/order/application/usecase/CancelOrderUseCaseIntegrationTest.java`

## 검증 대상

- SCN-001 대소문자만 다른 키로 차례로 만든 주문이 따로 생긴다 (FR-001, SC-001)
- SCN-002 악센트만 다른 키로 차례로 만든 주문이 따로 생긴다 (FR-001, SC-001)
- SCN-003 대소문자만 다른 키로 다른 주문의 결제를 시작하면 새 시도가 생긴다 (FR-002, SC-001)
- SCN-004 대소문자만 다른 키로 다른 주문을 취소하면 새 환불이 생긴다 (FR-003, SC-001)
- SCN-008 대소문자만 다른 키로 거의 동시에 만든 주문이 둘 다 생긴다 (FR-001, SC-001)
- SCN-009 같은 키로 거의 동시에 만든 주문은 하나만 생기고 뒤 요청은 처리 중으로 거절된다 (FR-004, SC-001)
- SCN-010 같은 키로 다시 만든 주문은 앞 주문을 돌려준다 (FR-004, SC-001)
- SCN-011 같은 키로 다시 시작한 결제는 앞 시도를 돌려준다 (FR-004, SC-001)
- SCN-012 같은 키로 다시 보낸 취소는 앞 취소 결과를 돌려준다 (FR-004, SC-001)
- SCN-013 Redis 장애 중에도 대소문자만 다른 키로 만든 주문이 따로 생긴다 (FR-001, SC-001)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 키 값(`abcDEF`·`abcdef`·`abcdéf`)을 그대로 쓴다. 시나리오의 상황과 기대 결과를 이미 모두 확인하는 테스트가 있으면 새로 만들지 않고 그대로 쓴다.
2. 기대 결과는 응답과 저장된 행으로 확인한다. 주문 생성은 응답의 주문 번호와 그 회원의 주문 수를, 결제 시작은 응답의 결제 번호와 그 주문의 결제 시도를, 주문 취소는 `CANCEL_IDEMPOTENCY_KEY_CONFLICT` 없이 접수됐는지와 그 결제에 딸린 환불을 본다.
3. 대소문자만 다른 키의 동시 주문 생성은 기존 주문 생성 동시성 테스트와 같은 방식으로 두 요청이 실제로 겹치게 해서 확인한다. 같은 키 동시 요청의 기존 테스트가 SCN-009를 이미 확인하면 그대로 둔다.
4. Redis 장애 경로는 기존 테스트처럼 처리 중 표시 저장소가 장애 예외를 던지게 해서 확인한다.
5. 테스트가 처음부터 통과해도 애플리케이션 코드를 바꾸지 않는다. 앞 step의 마이그레이션이 비교를 바꿨고, Redis 키와 Java 비교는 이미 바이트 그대로 비교한다. 테스트가 실패하면 원인이 이 설명과 다른 것이므로 멈추고 `status: blocked`로 끝낸다.
6. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/idempotency-key-case-sensitive/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 멱등 키를 소문자로 바꾸는 등 정규화하는 코드를 더하는 것. 이유: 이 작업은 바이트가 다른 키를 다른 요청으로 보기로 정했다.
- 하지 마라: H2로 도는 테스트(`./gradlew test`)에서 이 시나리오를 확인하는 것. 이유: H2는 MySQL과 비교 방식이 달라 마이그레이션이 바꾼 것을 확인하지 못한다.
- 하지 마라: 결제사 호출 로직, Redis 처리 중 표시의 키 형식, 입구 검증(헤더 누락·길이)을 바꾸는 것. 이유: 이 작업의 범위가 아니다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest --tests 'com.commerce.order.*' --tests 'com.commerce.payment.*'
./gradlew concurrencyTest --tests 'com.commerce.order.*'
```
