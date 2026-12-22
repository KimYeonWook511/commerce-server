# Plan: F06-v6-cart

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.

- 상태: Draft

---

## Summary

- 장바구니의 담기·조회·수량 변경·삭제를 F06-v6 계약에 맞춘다. 상품 20개 상한, 품절 상품 거부, 살 수 있는지와 장바구니 상품 수, 여러 상품 한 번에 지우기를 더한다. GitHub 이슈 #388의 장바구니 부분을 함께 고친다.
- 겹친 요청은 조건을 담은 SQL 한 문장으로 막는다. 수량은 "더해서 99 이하일 때만" `UPDATE`하고, 새 상품은 "20개보다 적거나 그 상품이 이미 있을 때만" `INSERT`한다. 20개 상한은 담기 트랜잭션의 격리 수준 `REPEATABLE READ`에 기댄다(ADR-L1).

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 조회 한 번은 쿼리 세 개(장바구니 상품, 상품, 재고)다.
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 데이터 모델(장바구니 상품의 수량·개수, 컬럼 삭제)과 인증(자기 장바구니만)에 닿는다. `spec.md`에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 아래 '복잡도·예외 기록'의 두 가지 말고는 없다.
  - 장바구니 상품은 회원과 상품을 번호로만 가리킨다(ddd `aggregate-refs-by-id`). 생성은 `CartItem.create` 한 곳에서만 한다(ddd `invariants-at-factory`). 살 수 있는지와 수량 규칙은 domain에 둔다(ddd `state-or-time-rule-in-domain`).
  - 장바구니만 바꾸는 트랜잭션은 `CartService` 한 클래스에 모은다(`package-structure.md` '서비스를 무엇으로 가르나'). 다시 시도는 트랜잭션 밖의 usecase에서 한다.
  - 유일 제약 위반과 데드락은 persistence adapter에서 도메인 예외로 바꾼다(`package-structure.md` '규칙을 강제하는 곳').
  - 엔티티를 바꾸므로 같은 작업에 Flyway V26을 넣는다(`persistence.md`).
  - 오류 코드는 계약 이름이다(ADR `20261205-pr439-error-code-contract-name.md`).
- **고칠 규칙 문서** (Root Sync에서 고친다):
  - `docs/conventions/optimistic-lock.md`: retry 표의 장바구니 예, "데드락은 다시 하지 않는다"에 장바구니 쓰기 예외, "retry — skip과 같은 기준"의 처음부터 다시 판정하는 흐름 목록에 장바구니 쓰기, 회원 요청의 충돌은 409가 된다는 줄에 장바구니 쓰기 예외, "조건부 UPDATE"의 "지금 이 저장소는 전이에 조건부 UPDATE를 쓰지 않는다"
  - `docs/conventions/exception.md`: find-first 예에서 장바구니 담기를 빼고, 다시 하지 않는 실패 가운데 데드락에 장바구니 쓰기는 다시 한다는 단서, 409로 답하지 않는 흐름 목록에 장바구니 쓰기, "유일 제약 위반을 도메인 예외로 바꾸는 경우"의 표에 장바구니 저장(보는 제약 `uk_cart_item_member_product`, 바꾸는 예외 `CartChangedConcurrentlyException`, 세 번 다 지면 `INTERNAL_ERROR`)
- **고칠 코드 주석**: `ContentionRetry`의 "데드락과 락 대기 시간 초과는 경합에 진 것으로 넘기지 않는다"를 장바구니 쓰기의 데드락 예외에 맞춘다.
- **트랜잭션 경계 점검**: 외부 시스템을 부르지 않는다.
- **시나리오 충족 점검**: `verification.md`의 시나리오를 이 설계로 모두 확인할 수 있다. 설계하면서 필요해진 P-SCN-012~023을 더했다.

## 구조 결정

- presentation이 요청 값을 직접 읽고, usecase가 쓰기와 상품 수 세기를 잇고, `CartService`가 트랜잭션마다 한 메서드를 맡는다. 상세는 `architecture.md`, 용어와 불변식은 `data-model.md`, 컬럼은 `db-schema.md`, 결정은 `adr.md`.
- API 형태는 가져온 `upstream/openapi.yaml`을 따른다. 루트 문서는 Root Sync에서 갱신한다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 책임 배치, 요청별 흐름, 격리 수준
- [x] `data-model.md` — 용어, aggregate 경계, 불변식
- [x] `db-schema.md` — 컬럼 삭제와 마이그레이션
- [ ] `api-spec.md` — 가져온 `upstream/openapi.yaml`을 따른다
- [x] `adr.md` — 채택한 설계 결정 staging
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번뿐이라 나누지 않는다.

- **`1-main`**: 규칙과 스키마, 쓰기 세 가지, 조회, API, 결제 완료의 빼기와 겹치는 경우. 끝 조건: `verification.md`의 서버 시나리오가 모두 통과한다.

## 복잡도·예외 기록

- **규칙의 조건이 SQL에도 있다**: 수량 상한과 상품 수 상한은 domain이 값을 갖고, SQL은 그 값을 매개변수로 받아 조건에 쓴다. 판단과 쓰기 사이에 다른 요청이 끼어들지 못하게 하려면 조건이 `UPDATE`·`INSERT` 문 안에 있어야 한다(ADR-L1).
- **회원 요청 가운데 장바구니 쓰기만 데드락을 다시 시도한다**: 저장소 규칙은 회원 요청의 데드락을 다시 시도하지 않는다. 담기의 조건부 `INSERT`와 겹치면 담기·수량 변경·삭제가 데드락으로 질 수 있고, 다시 하면 계약의 답이 나온다(ADR-L1, ADR-L3). 락 대기 시간 초과는 규칙대로 다시 하지 않는다.
