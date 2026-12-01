# Plan: exception-docs-archunit

- 상태: Draft

---

## Summary

- 문서 세 개의 틀린 문장을 코드와 ArchUnit에 맞춘다. 코드와 규칙은 바꾸지 않는다.

## 기술 맥락

- **스택**: 해당 없음
- **새 의존성**: 없음
- **성능·제약**: 해당 없음
- **규모·범위**: 문서 세 개
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·상태 전이를 설명하는 문장을 고치지만 코드와 데이터 모델은 바꾸지 않는다. 근거는 확정된 ADR(`20261201-pr433-persistence-exception-exposure-boundary`, `20261201-pr433-unique-violation-translation-in-adapter`, `20261201-pr431-unique-violation-find-first`)과 코드다.
- **참조 규약 위반 여부**: 없음. `docs/architecture.md`와 `docs/adr/README.md`를 구현 step에서 고치는 예외는 spec의 제약사항에 있다.
- **트랜잭션 경계·시나리오 충족**: 해당 없음. 모든 시나리오를 문서 글과 `ArchitectureRulesTest`로 확인한다.

## 구조 결정

- `docs/conventions/exception.md`는 문장을 고치고 절을 새로 만들지 않는다. 정해 둔 유일 제약의 목록은 이미 있는 표(유일 제약 위반을 도메인 예외로 바꾸는 경우)를 정본으로 둔다.
- `docs/adr/README.md`는 한 문장만 더한다.
- `docs/architecture.md`는 `order.cancel()`이 든 부분만 바꾼다.

## 설계 문서 구성

- [ ] 하위 설계 문서 없음 (구조·데이터·API를 바꾸지 않고 새로 정하는 결정이 없다)

## Phase 구성

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 문서 세 개를 고친다. 이 phase 끝에 "`exception.md`·ADR 규칙·architecture가 코드와 ArchUnit과 같은 말을 한다"가 검증된다.

## 복잡도·예외 기록

해당 없음
