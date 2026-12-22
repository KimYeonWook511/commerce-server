# Plan: F04-v5-product-catalog

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 구매자·관리자의 상품 목록이 검색·정렬·20개씩 나눠 보기·품절 표시를 하고, 관리자 목록·상세가 생기며, 등록·수정·삭제가 F04-v5 계약의 입력 제약·응답·겹침 결과를 따른다. GitHub 이슈 #480(가격 상한과 `int`를 넘는 값의 거부)을 함께 고친다.
- 검색은 영문 대문자만 소문자로 바꾼 검색용 이름을 바이트 그대로 비교하고, 수정·삭제는 상품 행을 비관 락으로 잡는다. 요청 값은 필드마다 직접 읽어 틀린 필드를 모두 `data`에 담는다. 기존 상품은 마이그레이션 한 번으로 입력 제약에 맞춘다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 목록 한 번은 쿼리 세 개(상품 수, 상품, 재고)다(건너뛸 수가 전체 이상이면 하나). 인덱스는 두지 않는다(`db-schema.md` '인덱스')
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 데이터 모델(컬럼·기존 행 정리), 상태 전이(판매 상태·삭제), 인증(관리자 기능)에 닿는다. `spec.md`에 미확정 마커가 없고, 기존 행 정리는 Clarifications에 정했다.
- **참조 규약 위반 여부**: 없음. 아래를 따른다.
  - 재고는 상품 번호로만 가리키고(ddd `aggregate-refs-by-id`), 품절로 보이는지는 엔티티 메서드가 판정한다(ddd `state-or-time-rule-in-domain`). 생성 규칙은 `Product.create` 한 관문이다(ddd `invariants-at-factory`).
  - 상품 도메인 안에서 끝나는 등록·수정·삭제·조회는 `ProductService` 한 클래스에 모은다(`package-structure.md` '서비스를 무엇으로 가르나'). `@Transactional`은 `application/service/`의 메서드에만 둔다. 잠금은 persistence adapter의 `…ForUpdate` 메서드로 드러낸다(`package-structure.md`).
  - 요청 값 오류는 common의 `InvalidRequestException`, 없는 상품은 `ProductException(PRODUCT_NOT_FOUND)`다. 잠금 대기 초과는 기존 공통 처리기로 처리한다(`exception.md`).
  - 엔티티를 바꾸므로 같은 작업에 Flyway V25를 넣는다(`persistence.md`).
  - 오류 코드는 계약 이름이다(ADR `20261205-pr439-error-code-contract-name.md`).
- **고칠 규칙 문서**: 없음
- **트랜잭션 경계 점검**: 외부 시스템을 부르지 않는다.
- **시나리오 충족 점검**: `verification.md`의 시나리오를 이 설계로 모두 확인할 수 있다. 겹침과 마이그레이션을 확인하는 방법도 그 문서 머리에 있다.

## 구조 결정

- presentation이 요청 값을 직접 읽고(`ProductWriteRequest`·`ProductListRequest`·`ProductIdPath`), application의 `ProductService`가 구매자·관리자 조회와 등록·수정·삭제를 맡는다. 규칙은 domain의 `ProductRules`와 `Product`에 둔다. 상세는 `architecture.md`, 용어와 불변식은 `data-model.md`, 컬럼과 마이그레이션은 `db-schema.md`, 결정은 `adr.md`.
- API 형태는 가져온 `upstream/openapi.yaml`을 따른다. 루트 `docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`는 Root Sync에서 갱신한다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 구조·레이어·책임 배치·데이터 흐름
- [x] `data-model.md` — 용어, 상태 전이, 불변식
- [x] `db-schema.md` — 컬럼과 마이그레이션
- [ ] `api-spec.md` — 가져온 `upstream/openapi.yaml`을 따른다
- [x] `adr.md` — 채택한 설계 결정 staging
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

쓰기와 읽기가 각자 한 번 통합·검증할 만큼 크고, 읽기의 검색이 쓰기 쪽 마이그레이션이 만드는 검색용 이름을 쓰므로 둘로 나눈다.

- **`1-write`**: 입력 규칙(`ProductRules`·`ProductWriteRequest`·`InvalidRequestException`), 엔티티의 다듬기·검색용 이름·품절로 보이는지, V25 마이그레이션, 등록·수정(`PUT`)·삭제의 응답과 잠금, 관리자 상세, 오류 코드 `PRODUCT_NOT_FOUND`, 경로 상품 번호 읽기. 쓰기의 결과를 관리자 상세로 확인할 수 있어 관리자 상세를 여기 둔다. 끝 조건: 이 phase에 속한 step들의 `## 검증 대상`이 `verification.md`가 정한 방법으로 통과한다.
- **`2-read`**: 구매자 목록·상세와 관리자 목록(검색·정렬·나눠 보기·품절 표시). 끝 조건: `verification.md`의 서버 시나리오가 모두 통과한다.

## 복잡도·예외 기록

해당 없음
