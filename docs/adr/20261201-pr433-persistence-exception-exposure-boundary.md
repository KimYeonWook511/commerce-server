# 상위 계층은 Spring DAO 추상 예외까지 다루되 무결성 위반은 application이 다루지 않고 구현체 예외는 infrastructure에 가둔다

- Status: accepted
- Date: 2026-12-01

## Context

상위 계층이 구현체에 묶인 예외를 알면 영속성 구현을 바꿀 때 함께 바뀐다. 반대로 구현에 묶이지 않은 추상 예외까지 막으면 단순 재시도에도 `saveAndFlush`와 변환 코드가 붙는다.

이 ADR은 예외 노출 경계를 정한 결정(→ PR#281)을 대체한다. 바뀐 것은 다음과 같다.

- application이 무결성 위반과 그 하위 타입을 다루지 않는다(→ PR#305). 유일 제약 위반과 필수값 누락·외래 키 위반이 한 타입으로 와서, application이 통째로 잡으면 결함까지 "잠시 후 다시"로 숨겨진다.
- 도메인 예외로 바꾸는 기준에 회원에게 답할 사실인 유일 제약 위반이 더해졌다(→ PR#305). 결제 시작의 유일 제약 위반은 안쪽이 따로 처리하지 않지만, 회원에게 "다른 요청이 먼저 잡았다"고 답할 수 있어 바꾼다. 기준을 넓힌다고 따로 적은 기록은 없고 코드와 그 주석에서 확인했다.

## Decision

예외 노출 경계를 **예외의 추상 수준**으로 긋는다. 구현체 예외는 infrastructure에 가둔다.

- **application·presentation**: 구현체에 묶인 구체 예외(`org.springframework.orm.*`, `org.hibernate.*` 예외, `jakarta.persistence` 예외)의 참조를 금지한다. 특정 구현에 묶이지 않은 Spring DAO 추상 예외(`org.springframework.dao.*`, 예: `OptimisticLockingFailureException`)는 다뤄도 된다. 추상 상위 타입을 catch하면 그 하위 구현체 타입이 다형적으로 걸리므로, 상위 계층이 구현체 타입 이름을 부를 일이 자체가 없다.
- **application의 무결성 위반**: 추상 예외여도 무결성 위반(`DataIntegrityViolationException`과 그 하위 타입)은 application이 참조하지 않는다. 제약 이름을 볼 수 있는 persistence adapter가 가른다.
- **domain**: 추상·구체 **둘 다** 참조 금지한다(가장 안쪽, 순수 도메인 로직).
- **번역은 의무가 아니라 선별적이다**: 기술 예외 → 도메인 예외 번역은 안쪽이 그 예외에 따라 다르게 처리해야 할 때와 회원에게 답할 사실로 정해 둔 유일 제약 위반일 때만(어느 제약인지는 함께 쓴 유일 제약 번역 ADR이 정한다) `infrastructure/persistence/` adapter가 `saveAndFlush`로 감지를 당겨 수행한다(유니크 위반 → 이미 존재/이중결제 차단, 버전 충돌 → skip 판단 등). 순수 재시도처럼 그 예외를 따로 처리하지 않으면 번역하지 않고, usecase가 DAO 추상 예외(`OptimisticLockingFailureException`)를 직접 잡아 새 트랜잭션으로 재시도하거나 끝단 핸들러로 흘려보낸다. 정해 둔 유일 제약 위반이 아니면 판단축은 "안쪽이 그 예외를 실제로 다루는가"다.
- presentation Controller는 낙관 락 충돌을 전파해야 하므로 충돌 예외 계층(DAO 추상 포함)을 참조하지 않는다. `OrderExpirationBatchConfig`의 fault-tolerance(`.retry`/`.skip`)는 충돌 타입을 프레임워크에 선언적으로 신고하는 경계라 business catch가 아니므로, 이 규칙의 명시적 예외처로 좁게 인정한다.
- 먼저 찾아 거르고 남은 유일 제약 위반을 안전망 500으로 보내는 것(→ PR#431)과 제약을 이름으로 식별하는 것(→ PR#228)은 유지된다.

## Consequences

- 순수 재시도 경로에 불필요한 `saveAndFlush`와 변환 코드가 붙지 않는다.
- application·presentation이 Spring 추상 타입(`org.springframework.dao`)에 의존한다. Spring은 교체 대상이 아니고 이 타입은 어느 영속성 구현도 가리지 않아 구현을 바꿔도 영향받지 않는다.
- application의 무결성 위반 참조는 ArchUnit(`integrityViolationIsTranslatedInAdapter`)이 막는다. ArchUnit은 presentation과, 상위 타입(`DataAccessException`)으로 잡는 것은 보지 않는다.
