# Plan: payment-approval-isolation

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 결제사가 멈추면 회원 승인 요청이 요청 스레드를 13초씩 쥐어 다른 API까지 멈춘다. 결제사 실패가 이어지면 회원 승인 흐름의 결제사 호출(결제사 승인 호출, 이력 조회)을 한동안 부르지 않고 503으로 거절한다.
- 승인 흐름(`RequestApprovalUseCase`)이 결제 상태 확인 뒤, 진행 중 전이 전에 서킷에 허락을 받는다. 서킷은 application의 port 뒤에 두고 Resilience4j로 구현한다. 무엇이 "결제사 실패"인지는 결제사 응답을 아는 어댑터가 결과 값에 실어 준다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: `io.github.resilience4j:resilience4j-circuitbreaker:2.4.0`(2026-03 배포, Java 17 이상). Spring Boot 연동 모듈(`resilience4j-spring-boot3`)과 AOP는 들이지 않는다.
- **성능·제약**: 서킷 판정은 메모리 안의 계산이라 승인 한 건에 더하는 시간이 무시할 만하다. 서킷 상태는 인스턴스 하나의 메모리에 있다(spec 가정).
- **규모·범위**: 측정은 결제 흐름 초당 20건 + 상품 목록 조회 초당 200건(spec 측정 조건).
- **미해결 기술 선택**: 없음.

## 원칙 점검

- **위험영역 점검**: 결제 흐름과 결제 상태 전이에 닿는다. spec.md에 미확정 표시가 없다(Design에서 정한 이름은 spec 용어집에 반영했다). 결제 상태·전이는 바뀌지 않고, 승인 전 서킷 거절은 진행 중 전이 전에 일어난다(FR-003). 이력 조회 전 서킷 거절은 기존 결과 불명 전이를 그대로 쓴다(FR-006).
- **트랜잭션 경계**: 바뀌지 않는다. `RequestApprovalUseCase`는 트랜잭션을 열지 않고, 서킷 허락은 트랜잭션 밖에서 받는다. 결제사 호출은 여전히 트랜잭션 밖이다.
- **레이어(`docs/conventions/package-structure.md`)**: 서킷은 외부 시스템(결제사)과의 연결 상태라 port(`application/port/`)와 adapter(`infrastructure/pg/`)로 나눈다. application은 Resilience4j를 모른다. 기술 클라이언트 설정은 그 기술을 쓰는 infrastructure에 둔다.
- **예외(`docs/conventions/exception.md`, `docs/adr/20260711-pr282-domain-exception-error-category.md`)**: 새 오류 코드는 `domain/exception/PaymentErrorCode`에 분류 `UNAVAILABLE`로 둔다. HTTP 상태 대응은 기존 `ErrorCategoryHttpStatus`가 한다.
- **결제사 어댑터 경계(`docs/adr/20260816-pr305-pg-adapter-boundary-and-read-timeout.md`)**: 어댑터는 예외를 던지지 않고 결과 값으로 돌려준다는 결정을 지킨다. "결제사 실패" 여부도 결과 값의 필드로 싣는다. 결제사 전용 타입(`GatewayExchange` 등)은 infrastructure 밖으로 나가지 않는다.
- **`PgErrorType`의 "판정에 쓰지 않는다"**: 지키는 쪽을 택한다. 서킷 판정은 `PgErrorType`·`httpStatus`를 application에서 읽지 않고, 어댑터가 결제사 응답을 결과 값으로 바꿀 때 같이 정한 값으로 한다.
- **로그(`docs/conventions/logging.md`, `docs/conventions/exception.md`)**: 서킷 열림은 결제사가 죽었다는 운영 주목이라 WARN, 반열림·닫힘은 INFO다. 이 범주와 503 로그 규칙이 지금 규칙 문서와 어긋나 같은 작업에서 고친다. 고칠 절의 목록은 spec.md 범위가 정본이고 step 4가 그 목록을 그대로 고친다.
- **테스트(`docs/conventions/testing.md`)**: 승인 흐름 통합 테스트는 지금처럼 결제사 port를 mock으로 두고 호출 기록 저장 실패를 저장소 spy로 일으킨다. "Application 통합 테스트 Mock 사용 금지"가 이와 어긋나 같은 작업에서 규칙을 실제와 맞춘다(spec Clarifications 2026-11-27).
- **ddd 검사**: 서킷 상태는 결제 aggregate 밖에 있고 결제를 식별자로도 참조하지 않는다. 결제 엔티티에 새 상태·setter가 생기지 않는다. "결제사 실패" 판정은 결제사 응답 해석이라 도메인 규칙이 아니라 어댑터의 일이다.
- **시나리오 충족**: `scenarios.md`의 22개를 아래 "시나리오별 확인 자리"로 모두 확인할 수 있다.

## 구조 결정

자세한 흐름은 `architecture.md`에 있다.

1. **port `PgCallGuard`** (`payment/application/port/`): 결제사를 불러도 되는지 묻는다. 허락이면 `PgCallPermit`을 돌려주고, 서킷 거절이면 빈 값을 돌려준다. `PgCallPermit`은 어댑터의 결과 값을 받으면 `complete(gatewayFault)`, 결과 값 없이 끝나면 `release()`를 한 번 부른다.
2. **adapter `CircuitBreakerPgCallGuard`** (`payment/infrastructure/pg/`): Resilience4j `CircuitBreaker`를 직접 호출로 쓴다(아래 "붙이는 방식"). 허락은 `tryAcquirePermission()`, 완료는 `onSuccess`·`onError`, 반납은 `releasePermission()`이다. 값은 `payment.pg.circuit-breaker.*` 설정에서 읽고, 기본값은 FR-001의 값이다. 열림 시간이 결제사 연결 + 읽기 제한 시간보다 길지 않으면 시작할 때 실패한다(FR-008). 상태 전환 이벤트로 로그를 남긴다.
3. **결과 값에 `gatewayFault`** (`PgApproveResult`, `PgHistoryResult`): 어댑터가 FR-002와 `architecture.md`의 판정표대로 채운다.
4. **`RequestApprovalUseCase` 순서**: 결제 상태 확인(READY만 진행) → 서킷 허락(거절이면 `PAYMENT_PG_UNAVAILABLE`) → 진행 중 전이·호출 기록(실패하면 `release()` 후 지금처럼 처리) → 결제사 승인 호출 → `complete(gatewayFault)` → 결과 판정. 이력 조회가 필요하면 다시 허락을 받고, 거절이면 지금의 결과 불명 처리로 간다. 받은 허락은 `finally`에서 끝내, 어떤 경로로 끝나든 `complete`나 `release` 중 하나가 정확히 한 번 불린다(FR-010).
5. **`GlobalExceptionHandler`**: 커스텀 예외 중 분류 `UNAVAILABLE`(503)은 ERROR로 남기지 않는다. 나머지 5xx는 지금 그대로다.
6. **부하 측정**: 새 시나리오 `payment-pg-outage`가 `payment-baseline`의 결제 흐름을 쓰고, 가짜 결제사의 장애를 측정 도중에 켜고 끈다. 가짜 결제사에 장애 설정을 실행 중 바꾸는 요청을 더한다.

### 붙이는 방식: 직접 호출

직접 호출은 어노테이션이나 decorator 없이 승인 흐름이 port를 거쳐 Resilience4j의 `tryAcquirePermission()`·`onSuccess`·`onError`·`releasePermission()`을 필요한 자리에서 부르는 방식이다. Clarify에서 Design으로 미룬 선택이다. 어노테이션은 경계용 빈을 새로 만들어야 하고 결과 값으로 실패를 가르려면 별도 설정이 필요해 막는 지점이 코드에 보이지 않는다. decorator는 승인 흐름의 분기(진행 중 전이에서 짐, 호출 기록 실패, 결과 판정)를 람다 하나에 넣어야 한다. 직접 호출은 port 뒤에 숨기면 승인 흐름에는 "허락 받기 → 완료 또는 반납" 두 줄만 보이고, Resilience4j는 adapter 한 파일에만 있다.

### 시나리오별 확인 자리

정본은 각 step 문서의 `## 검증 대상`이다. 아래는 그 배치를 모은 것이다.

| 확인 자리 | 시나리오 | 실행 |
| --- | --- | --- |
| `CircuitBreakerPgCallGuard` 단위 테스트 (실제 Resilience4j, 열림 시간만 짧게) — 1-guard step 1 | SCN-004~010(서킷 수준), 017, 018 | `./gradlew test` |
| `CircuitBreakerPgCallGuard` 반열림 동시 허락 테스트 (`concurrency` 태그) — 1-guard step 1 | SCN-006(동시 도착) | `./gradlew concurrencyTest` |
| `GatewayAdapter` 테스트 (가짜 응답으로 `gatewayFault` 확인) — 1-guard step 2 | SCN-011, 012, 013 | `./gradlew test` |
| `RequestApprovalUseCase` 통합 테스트 (결제사 port는 mock, 서킷은 실제) — 1-guard step 3 | SCN-001, 002, 003, 010, 011, 012, 013, 015, 016 | `./gradlew integrationTest` |
| `RequestApprovalUseCase` 동시성 테스트 — 1-guard step 3 | SCN-014 | `./gradlew concurrencyTest` |
| `GlobalExceptionHandler` 테스트 — 1-guard step 4 | SCN-019 | `./gradlew test` |
| 부하 측정 `payment-pg-outage` — 2-measure step 3 | SCN-020, 021, 022 | `load-test/run.sh` |

**테스트 사이 서킷 상태 격리**: 통합 테스트들은 Spring 컨텍스트를 함께 쓰고, 기존 테스트 다수가 결제사 실패를 mock으로 돌려준다. 그대로 두면 다른 테스트가 서킷을 열어 무관한 테스트가 503을 받는다. 그래서 `test` 프로필에서는 판단 시작 최소 호출 수와 최근 호출 수를 크게 두어 서킷이 열리지 않게 하고, 서킷을 확인하는 테스트만 자기 설정과 서킷 초기화로 돈다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 승인 흐름 순서, port·adapter 배치, 측정 구성
- [ ] `data-model.md` — 결제 상태·전이가 바뀌지 않는다
- [ ] `db-schema.md` — 스키마 변경 없음
- [x] `api-spec.md` — 승인 API에 503 실패 응답 하나
- [x] `adr.md` — 서킷만 두고 Bulkhead를 미룬 결정, "결제사 실패"를 어댑터가 정하는 결정, 503을 ERROR에서 빼는 결정
- [ ] `research.md` — 미해결 기술 선택이 없다

## Phase 구성 *(필수)*

부하 측정은 서킷이 구현돼야 의미가 있고, 측정 결과는 구현을 테스트로 확인한 뒤에 봐야 원인을 가를 수 있다. 그래서 둘로 나눈다.

- **`1-guard`**: 서킷 port·adapter, 승인 흐름 변경, 어댑터의 `gatewayFault`, 새 오류 코드, 503 로그 규칙, 로그 컨벤션 문서. 이 phase 끝에 "서킷 동작과 결제 상태 계약이 테스트로 확인된다"(SCN-001~019).
- **`2-measure`**: 가짜 결제사의 실행 중 장애 전환, 새 부하 시나리오 `payment-pg-outage`, 고치기 전·뒤 측정과 결과 문서. 이 phase 끝에 "결제사가 멈춰도 30초 뒤부터 다른 API가 평소 응답이고 돈이 어긋나지 않는다는 측정 결과가 있다"(SCN-020~022).

## 복잡도·예외 기록

해당 없음.
