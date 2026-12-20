# Plan: F07-v7-stock-restore-eventual

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 주문 만료의 재고 복구 소비가 짧은 장애로 실패해도 재고가 돌아오게 하고, 메시지를 DLT(처리에 실패한 메시지를 따로 모아 두는 토픽)로 보내면 운영자가 그 주문을 알게 한다.
- 소비자의 다시 시도를 늘리고, DLT로 보내는 recoverer 뒤에 수동 검토 Slack 알림을 붙인다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 다시 시도하는 동안 그 파티션의 다른 재고 복구가 기다린다(`spec.md` Edge Cases). 값은 `architecture.md` '다시 시도 설정'
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음. spring-kafka 3.3.11의 `FailedRecordTracker`·`DefaultBackOffHandler`·`SeekUtils` 동작을 소스로 확인했다(`architecture.md` '예외 및 실패 처리')

## 원칙 점검

- **위험영역 점검**: 데이터 모델(재고 수량)과 상태 전이(주문 만료의 재고 복구)에 닿는다. `spec.md`에 미확정 마커가 없다. 재고를 늘리는 트랜잭션과 처리 기록은 바꾸지 않는다.
- **참조 규약 위반 여부**: 위반 없음.
  - `docs/conventions/package-structure.md`: 알림 port는 `outbox.stock.application.port`에, recoverer는 Kafka 기술 타입을 쓰므로 `outbox.stock.infrastructure.messaging`에 둔다. port를 부르는 쪽이 infrastructure뿐인 것은 '메시지 브로커'의 "DLQ 처리는 adapter에서 한다"를 따른 것이다. `@KafkaListener` 위치와 `@Transactional` 위치는 바뀌지 않는다.
  - `docs/conventions/logging.md`: DLT로 보낸 원인 예외와 알림 실패는 사람이 손대야 풀리므로 ERROR와 전체 stack으로 남긴다.
  - `docs/conventions/exception.md`: 새 예외 타입과 오류 코드가 없다. recoverer는 '보상 catch 안의 2차 작업'대로 원인 예외를 먼저 남기고, DLT로 보내기가 실패하면 원인 예외를 `addSuppressed`로 담아 던진다.
  - ddd 방법론: 도메인 모델·aggregate 경계·용어가 바뀌지 않아 용어집과 aggregate 문서를 새로 쓰지 않는다.
- **트랜잭션 경계 점검**: Slack 호출은 recoverer에서 일어나고, recoverer는 소비 트랜잭션이 롤백된 뒤 트랜잭션 밖에서 돈다.
- **시나리오 충족 점검**: P-SCN-001~004는 기존 Testcontainers Kafka 통합 테스트 구조(소비 서비스 mock)에 알림 port mock을 더해 확인한다. P-SCN-005는 실제 DB 통합 테스트와 동시성 테스트로, P-SCN-006~009는 단위 테스트로 확인한다.

## 구조 결정

- 다시 시도는 지금의 블로킹 재시도(`DefaultErrorHandler` + `ExponentialBackOffWithMaxRetries`)를 그대로 쓰고 값만 바꾼다.
- 다시 시도를 다 쓰면 부르는 recoverer로, DLT에 보내는 `DeadLetterPublishingRecoverer`를 알리는 recoverer(`architecture.md` '알리는 recoverer')로 감싸 쓴다. DLT로 보내기가 실패하면 예외를 그대로 던져 spring-kafka가 그 메시지를 다시 소비하게 하고, 알림이 실패하면 삼킨다(`adr.md` ADR-L1).
- 알림은 재고 복구 port로 보내고, 그 port를 결제 모듈의 Slack 어댑터가 함께 구현한다(`adr.md` ADR-L2).
- 상세는 `architecture.md`.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — recoverer와 알림 port의 배치, 다시 시도 설정, 실패 처리
- [ ] `data-model.md` — 도메인 모델이 바뀌지 않는다
- [ ] `db-schema.md` — 스키마가 바뀌지 않는다
- [ ] `api-spec.md` — API가 바뀌지 않는다
- [x] `adr.md` — DLT로 간 복구를 알리고 다시 처리는 미루는 결정, 알림 어댑터 배치
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 다시 시도 설정, 알리는 recoverer, 재고 복구 알림 port와 Slack 구현, 같은 메시지를 다시 소비해도 재고가 한 번만 느는 것의 테스트. 이 phase 끝에 "일시 장애 뒤 회복하면 재고가 한 번만 돌아오고, 다시 시도를 다 쓰면 DLT와 수동 검토 알림이 남는 것"이 검증된다.

## 복잡도·예외 기록

해당 없음
