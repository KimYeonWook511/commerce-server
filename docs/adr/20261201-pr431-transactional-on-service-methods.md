# `@Transactional`은 메서드에만 붙이고 재시도 흐름은 트랜잭션 밖의 다른 빈에 둔다

- Status: accepted
- Date: 2026-12-01

## Context

클래스에 `@Transactional(readOnly = true)`를 붙이고 메서드에서 덮어쓰면, 메서드만 봐서는 트랜잭션 정책을 알 수 없고 애너테이션을 빠뜨렸을 때 readOnly가 조용히 적용된다. 메서드에만 붙이면 누락이 "트랜잭션 없음"으로 바로 드러난다.

이 ADR은 응용 Service의 `@Transactional`을 method-level에만 붙이는 결정(→ PR#166)을 대체한다. 그 결정은 새로 만드는 Service에만 적용했는데, 같은 이유가 기존 도메인에도 유효해 모든 도메인으로 넓어졌다(→ PR#248). outer Service와 Processor의 이름도 `UseCase`와 `Service`로 바뀌었다(→ PR#248).

## Decision

모든 도메인의 application 클래스에 class-level `@Transactional` 부착을 금지한다. 모든 트랜잭션 경계는 method-level `@Transactional`로만 표현한다.

retry loop를 포함하는 `UseCase`는 어노테이션 없이 두고, 트랜잭션 경계는 별도 `Service` 빈의 method-level `@Transactional`이 책임진다.

retry/멱등 등 트랜잭션 외부에서 처리해야 할 흐름은 `UseCase`가 어노테이션 없이 담당하고, 실제 트랜잭션은 별도 `Service` 빈에 method-level `@Transactional`로 둔다. retry attempt마다 빈 경계를 넘어가며 새 트랜잭션·새 persistence context가 시작되고, self-invocation 함정이 회피된다.

## Consequences

- 메서드 수만큼 애너테이션이 반복된다. 조회 메서드에도 `@Transactional(readOnly = true)`를 메서드마다 붙인다.
- class-level `@Transactional`과 `usecase/`의 `@Transactional`은 ArchUnit이 막는다.
- `StockDecreaseConcurrencyService`는 예외다. 락 방식을 비교하려고 이 결정 전부터 있던 코드로 `TransactionTemplate`을 쓰며, 운영 요청 경로에서 부르지 않는다.
