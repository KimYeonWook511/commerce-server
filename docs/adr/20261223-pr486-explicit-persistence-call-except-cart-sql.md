# 응용 계층은 영속화 호출을 명시적으로 표현하고, 조건을 담은 SQL로 쓰는 장바구니 담기·수량 변경은 그 SQL을 부른다

- Status: accepted
- Date: 2026-12-23

## Context

- 이 ADR은 PR#166의 "응용 계층은 영속화 호출을 명시적으로 표현한다"를 대체한다.
- 옛 결정은 장바구니 담기와 수량 변경도 엔티티를 고친 뒤 `save()`를 부르는 대상으로 들었다. 둘은 이제 조건을 담은 SQL 한 문장으로 쓴다("겹친 장바구니 요청은 조건을 담은 SQL로 막고, 상품 20개 상한은 REPEATABLE READ의 조건부 INSERT로 지킨다", PR#486). 엔티티를 고쳐 저장하면 읽은 뒤에 겹친 요청이 바꾼 값을 덮어쓴다. 바뀌지 않은 결정은 아래에 옮긴다.

## Decision

- 응용 계층은 영속화 호출을 명시적으로 표현한다.
- 응용 Service가 도메인 객체의 상태를 변경한 뒤 영속화가 필요한 경우, JPA dirty checking에 묵시적으로 기대지 않고 `repository.save(entity)`를 명시적으로 호출한다. managed entity의 `save()`는 JPA 내부에서 no-op이지만, 응용 코드 표면에 "이 시점에 저장 의도"를 드러내는 것이 본 ADR의 목적이다.
- **적용 범위**: 2026-05-29 이후 신설되는 응용 Service에 적용한다. 기존 도메인의 dirty checking 의존 코드 마이그레이션은 별도 트랙으로 분리한다.
- 장바구니 담기와 수량 변경은 엔티티를 고쳐 `save()`하지 않고, 저장소 port의 `addQuantity`·`insertIfNotFull`·`changeQuantity`를 부른다. 이 호출도 저장한다는 것을 코드에 드러낸다.
- **새 entity insert와의 차이**: transient entity(`id == null`)의 `save()`는 JPA persist 경로라 호출이 없으면 INSERT가 일어나지 않는다. 본 ADR은 그 외 update 경로에도 동일하게 명시 호출하라는 정책이다. detached entity의 `save()`(merge)는 모든 필드를 덮어써 동시 갱신을 깨뜨리는 위험 경로다. 장바구니의 SQL은 실행한 뒤 영속성 컨텍스트를 비워 앞서 읽은 `CartItem`이 detached가 되므로, 그 뒤에 그 엔티티를 `save()`하지 않는다.

## Consequences

- 저장하는 자리가 응용 코드에 보인다. managed entity의 `save()`는 동작에 필요 없는 한 줄이 는다.
