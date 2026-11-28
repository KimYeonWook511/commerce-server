# Step 1 — pg-call-circuit-breaker

## 목표

회원 승인 흐름이 "결제사를 불러도 되나"를 묻는 port `PgCallGuard`와, 그것을 Resilience4j 서킷브레이커로 구현한 adapter를 만든다. 승인 흐름에 붙이는 것은 step 3이 한다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — FR-001(서킷 값과 반열림 규칙), FR-007(로그), FR-008(설정), FR-010(허락 반납)
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md`
- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — 배치, "서킷 값과 설정", `PgCallPermit`을 한 번만 끝내는 이유
- `docs/spec-harness/specs/payment-approval-isolation/plan.md` — "구조 결정" 1·2, "붙이는 방식: 직접 호출"
- `docs/conventions/package-structure.md` — port·adapter 배치, 기술 클라이언트 설정 위치
- `docs/conventions/logging.md` — 레벨 기준
- `docs/conventions/testing.md`

## 검증 대상

서킷 수준에서 확인한다. "승인이 503을 받는다"는 허락이 비는 것으로, "결제사로 간다"는 허락을 받는 것으로 본다. 승인 흐름의 응답은 step 3이 확인한다.

- SCN-004 결과가 10건 모이기 전에는 실패만 있어도 열리지 않는다 (FR-001)
- SCN-005 최근 20건 중 실패가 50%에 닿으면 열리고, 그 아래면 열리지 않는다 (FR-001)
- SCN-006 열린 지 30초가 지나면 도착 순서대로 5건만 결제사로 보내고 나머지는 거절한다 (FR-001) — 여러 thread가 함께 허락을 구해도 허락은 5건
- SCN-007 시험 호출 5건 중 실패가 2건 이하면 닫힌다 (FR-001, SC-003)
- SCN-008 시험 호출 5건 중 실패가 3건 이상이면 다시 열린다 (FR-001)
- SCN-009 닫힌 뒤에는 결과를 0건부터 다시 센다 (FR-001)
- SCN-010 시험 호출 허락이 결제사를 부르지 못하거나 예외로 끝나도 서킷이 반열림에 갇히지 않는다 (FR-010) — 반열림에서 받은 허락을 `release()`하면 다음 요청이 시험 호출로 허락되는지, `complete`·`release`를 두 번 불러도 한 번만 반영되는지
- SCN-017 서킷 상태가 바뀌면 열림은 WARN, 반열림·닫힘은 INFO 로그가 남는다 (FR-007)
- SCN-018 서킷 값은 설정에서 읽고, 열림 시간이 호출 최대 시간(13초) 이하면 서버가 뜨지 않는다 (FR-008)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 건수·비율·경계(9건 뒤 10번째, 실패 9/20에서 10/20, 시험 호출 6번째, 5건 중 3건)를 그대로 쓴다. 실제 Resilience4j `CircuitBreaker`로 돌린다. 단위 테스트는 열림 시간을 짧게 준 `CircuitBreakerConfig`로 `CircuitBreaker`를 직접 만들어 `CircuitBreakerPgCallGuard`에 넣으므로 지시 5의 하한 검사를 거치지 않는다. 하한 검사(SCN-018의 기동 실패)는 설정 빈 테스트로만 확인한다. 반열림의 동시 허락은 여러 thread를 함께 출발시켜 허락 수를 센다. 이 테스트는 `docs/conventions/testing.md` 태그 규칙대로 `concurrency` 태그를 달아 `./gradlew concurrencyTest`로 돈다.
2. `build.gradle`에 `io.github.resilience4j:resilience4j-circuitbreaker:2.4.0`를 더한다.
3. `payment/application/port/`에 `PgCallGuard`(`Optional<PgCallPermit> tryAcquire()`)와 `PgCallPermit`(`complete(boolean gatewayFault)`, `release()`)을 둔다. application 쪽 타입에는 Resilience4j 타입이 나오지 않는다.
4. `payment/infrastructure/pg/`에 `CircuitBreakerPgCallGuard`를 둔다. 허락은 `tryAcquirePermission()`, 완료는 `gatewayFault`가 true면 `onError`, false면 `onSuccess`, 반납은 `releasePermission()`이다. 걸린 시간은 허락을 받은 때부터 잰다. `PgCallPermit`은 처음 부른 `complete`나 `release` 하나만 반영하고 그 뒤 호출은 무시한다.
5. `PgCircuitBreakerProperties`(`payment.pg.circuit-breaker.*`)와 `PgCircuitBreakerConfig`를 둔다. 키와 기본값은 `architecture.md` "서킷 값과 설정"의 다섯 개다. 기본값은 코드에 두고 `application.yml`에는 적지 않는다. 창은 호출 수 기준이다. 느린 호출 판정과 열림 → 반열림 자동 전환은 켜지 않는다. 열림 시간이 회원 요청 결제사 클라이언트의 연결 + 읽기 제한 시간(`payment.pg.naverpay.timeout.connect-millis`·`read-millis`, `ClientConfig`가 읽는 값)보다 길지 않으면 빈을 만들 때 실패시켜 서버가 뜨지 않게 한다. 이 검사는 설정에서 `CircuitBreaker`를 만드는 이 한 곳에만 둔다. `CircuitBreakerPgCallGuard`는 만들어진 `CircuitBreaker`를 받는다.
6. 상태 전환 이벤트로 로그를 남긴다. OPEN으로 갈 때 WARN, HALF_OPEN·CLOSED로 갈 때 INFO 한 줄이다. 거절될 때마다 남기는 로그는 없다.

## 주의사항

- 하지 마라: `resilience4j-spring-boot3`나 AOP(`@CircuitBreaker`)를 들이는 것. 이유: 거절을 진행 중 전이 앞에서 해야 하고 실패를 예외가 아닌 결과 값으로 가르므로, 승인 흐름이 허락·완료·반납을 직접 부르는 방식으로 정했다(`plan.md` "붙이는 방식: 직접 호출").
- 하지 마라: 서킷 판정에 `PgErrorType`·HTTP 상태를 읽는 것. 이유: 무엇이 실패인지는 결제사 어댑터가 `gatewayFault`로 정한다(step 2). 서킷은 받은 boolean만 센다.
- 하지 마라: `RequestApprovalUseCase`를 이 step에서 고치는 것. 이유: 승인 흐름 변경과 그 테스트 격리는 step 3이 함께 한다.
- 하지 마라: 시나리오 식별자를 테스트 이름·주석에 남기는 것. 이유: spec은 작업 후 아카이브되고 코드만 남는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew concurrencyTest
```
