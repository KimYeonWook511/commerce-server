# Plan: F05-v4.1-admin-stock

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.

- 상태: Draft

---

## Summary

- 운영자의 재고 조회·늘리기·줄이기·이력 조회를 F05-v4.1 계약에 맞춘다. 재고 멱등 키, 재고 상한, 메모, 이력 페이지 나누기를 더하고 초기 재고 만들기를 없앤다. GitHub 이슈 #388의 재고 부분을 함께 고친다.
- 재고 행은 상품을 등록할 때 0으로 만들고, 주문으로 바뀐 재고까지 모든 변경을 같은 트랜잭션에서 이력으로 남긴다(ADR-L1).
- 재고 멱등 키는 이력에 묶는다. 겹친 요청은 재고 행 잠금과 유일 제약으로 차례를 세우고, 진 요청은 처음부터 다시 판정한다(ADR-L2).

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 주문 하나가 재고 행을 잠근 시간이 약 0.2ms 는다(ADR-L1). 이력 저장을 더하기 앞뒤의 앱 전체 처리 속도를 측정해 남긴다(P-FR-004).
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 데이터 모델(이력 테이블, 재고 행 채우기)과 재고 수량에 닿는다. `spec.md`에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 아래 '복잡도·예외 기록' 말고는 없다.
  - 이력은 상품·회원·주문을 번호로만 가리킨다(ddd `aggregate-refs-by-id`). 이력은 두 팩토리로만 만든다(ddd `invariants-at-factory`). 재고 부족과 상한은 `Stock`이 판단한다(ddd `state-or-time-rule-in-domain`).
  - 운영자의 재고 변경과 조회는 재고 도메인 안에서 끝나므로 `AdminStockService` 한 클래스에 모은다(`package-structure.md` '서비스를 무엇으로 가르나'). 상품 등록은 재고까지 바꾸게 되므로 같은 규칙에 따라 `CreateProductService`로 가른다. 다시 판정은 트랜잭션 밖의 usecase에서 한다.
  - 유일 제약 위반은 persistence adapter에서 도메인 예외로 바꾼다(`exception.md` '유일 제약 위반을 도메인 예외로 바꾸는 경우').
  - 엔티티를 바꾸므로 같은 작업에 Flyway V27을 넣는다(`persistence.md`).
  - 오류 코드는 계약 이름이다(ADR `20261205-pr439-error-code-contract-name.md`).
- **고칠 규칙 문서** (Root Sync에서 고친다):
  - `docs/conventions/exception.md`: 다음 자리에 재고를 더한다. "유일 제약 위반을 도메인 예외로 바꾸는 경우"의 표(재고 이력 저장, 보는 제약 `uk_stock_history_operator_idempotency`, 바꾸는 예외 `DuplicateStockIdempotencyKeyException`, 세 번 다 지면 `INTERNAL_ERROR`)와 표 위의 '지금 바꾸는 곳' 개수, 먼저 찾는 흐름의 목록, 409로 답하지 않는 흐름의 목록, "도메인 예외의 타입과 상속" 표의 예, 다시 하는 실패의 목록
  - `docs/conventions/optimistic-lock.md`: 처음부터 다시 판정하는 흐름의 목록. "잠금 뒤에 읽은 값은 잠금 앞 캐시에서 오지 않는다"에는 잠금보다 먼저 잠그지 않는 조회를 하지 않았을 때만 성립한다는 조건. 먼저 하면 `REPEATABLE READ`에서는 잠근 뒤의 일반 조회도 옛 값을 본다
- **트랜잭션 경계 점검**: 외부 시스템을 부르지 않는다.
- **시나리오 충족 점검**: `verification.md`의 시나리오를 이 설계로 모두 확인할 수 있다.

## 구조 결정

- 책임 배치와 흐름은 `architecture.md`, 용어와 불변식은 `data-model.md`, 컬럼과 마이그레이션은 `db-schema.md`, 결정은 `adr.md`.
- API 형태는 가져온 `upstream/openapi.yaml`을 따른다. 루트 문서는 Root Sync에서 갱신한다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 책임 배치, 요청별 흐름, 오류 코드
- [x] `data-model.md` — 용어, aggregate 경계, 불변식
- [x] `db-schema.md` — 이력 테이블과 마이그레이션
- [ ] `api-spec.md` — 가져온 `upstream/openapi.yaml`을 따른다
- [x] `adr.md` — 채택한 설계 결정 staging
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번뿐이라 나누지 않는다.

- **`1-main`**: 스키마와 도메인, 주문 쪽 이력, 운영자 API, 동시 요청 처리, 부하 측정 스크립트. 끝 조건: `verification.md`의 시나리오 가운데 웹이 확인하는 것과 P-SCN-018을 뺀 모두가 통과한다.
- P-SCN-018(부하 측정)은 로컬 인프라를 띄워야 해서, phase가 끝난 뒤 메인 세션이 PR 전에 측정해 결과를 남긴다.

## 복잡도·예외 기록

- **주문이 쓰는 재고 서비스 셋(`CheckStockService`·`DecreaseStockService`·`IncreaseStockService`)은 합치지 않는다.** `package-structure.md`의 규칙대로면 `AdminStockService`와 한 클래스에 모을 수 있지만, 이 작업은 주문 흐름을 이력에 필요한 만큼만 고친다.
- **잠금 방식을 비교하는 실험용 코드는 남긴다.** 이력을 남기지 않고 재고를 바꾸지만 API가 부르지 않는다. 주문의 재고 차감 메서드를 빌려 쓰던 `OrderCreateConcurrencyService`만 별도 메서드를 부르게 바꾼다.
- **`AdminStockService`는 `Product`와 `Member`를 읽기만 하고 바꾸지 않는다.**
