# Plan: F08-v5-order-history

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 주문 목록·상세가 계약의 구분(`PENDING`·`PAID`·`CANCELED`·`REJECTED`)과 취소 환불·불성립 환불을 내보내고, 보이지 않는 주문은 목록에서 빼고 상세에서 없는 주문으로 답한다. 결제 시도마다의 결과는 내보내지 않는다.
- 구분과 환불 요약은 조회할 때 계산한다. 목록은 보일 만한 결제 시도가 있는 주문을 결제 테이블에서 골라 나눠 읽는다. 모든 값은 읽기 전용 트랜잭션 하나에서 읽는다. 진행 중인 주문 조회는 `Clock`으로 결제 기한을 판단한다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 목록 한 번의 쿼리는 5번, 주문 상세는 4번으로 주문·품목·시도·환불 수와 상관없다(`architecture.md` '쿼리 수'). 잠금을 쓰지 않는다
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제(환불 요약)·인증·상태 전이(구분)에 닿는다. 상태를 바꾸지 않고 읽기만 한다. `spec.md`에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 없음. 아래를 따른다.
  - 다른 도메인의 조회는 order의 port를 payment infrastructure가 구현한다(`package-structure.md`, `docs/architecture.md` 도메인 책임의 `order` 항목).
  - 구분 규칙은 order 도메인에 둔다(ddd `state-or-time-rule-in-domain`). 결제 시도 엔티티를 받지 않고 사실만 받는다(ddd `aggregate-refs-by-id`).
  - 요청 값 오류는 `CommonException(INVALID_REQUEST)`, 없는 주문은 `OrderException(ORDER_NOT_FOUND)`로 던진다(`exception.md`).
  - 인덱스는 Flyway V23으로 더한다(`persistence.md`).
- **고칠 규칙 문서**: 없음
- **트랜잭션 경계 점검**: 결제사를 부르지 않는다.
- **시나리오 충족 점검**: `verification.md`의 시나리오를 이 설계로 모두 확인할 수 있다. F08-SCN-027·028의 겹침은 ADR-L2의 한 트랜잭션 읽기로 응답마다 한 모습이 되고, 쓰기가 반드시 두 읽기 사이에 끼게 만든 동시성 테스트로 본다.

## 구조 결정

- `OrderQueryService`가 목록·상세를 `OrderHistoryPaymentReader` port로 결제 사실을 읽어 `OrderHistoryStatus`로 구분을 정한다. 흐름은 `architecture.md`, 용어와 기대는 불변식은 `data-model.md`, 인덱스는 `db-schema.md`, 결정은 `adr.md`.
- API 형태는 가져온 `upstream/openapi.yaml`을 따른다. 루트 `docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`는 Root Sync에서 갱신한다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 구조·레이어·책임 배치·데이터 흐름
- [x] `data-model.md` — 용어, 기대는 불변식
- [x] `db-schema.md` — 인덱스 하나
- [ ] `api-spec.md` — 가져온 `upstream/openapi.yaml`을 따른다
- [x] `adr.md` — 채택한 설계 결정 staging
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 주문 목록·상세의 계약 응답, 입력 거부, 진행 중인 주문 조회의 `Clock`. 이 phase 끝에 "`verification.md`의 서버 시나리오가 단위·슬라이스·통합·동시성 테스트로 통과한다".

## 복잡도·예외 기록

해당 없음
