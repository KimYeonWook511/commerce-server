# Plan: F02-v8-refund-admin-retry

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 운영자 환불 대상으로 넘어간 환불을 운영자가 목록에서 보고 운영자 환불해 끝내게 하고, 넘긴 뒤 서버가 스스로 조회하는 배치와 운영자가 결제사 밖에서 돌려준다는 전제의 알림을 없앤다.
- 운영자 환불은 환불 행에 운영자 환불 시작 시각을 남겨 집고, 토스를 먼저 조회한 뒤 필요할 때만 마지막 답에 맞는 토스 멱등 키로 한 번 보낸다. 상태는 처리하는 동안에도 `MANUAL_REVIEW`다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 운영자 환불 한 번은 토스 호출 두 번(조회·취소, 각각 연결 3초·읽기 10초)을 한다. 운영자 환불 시작 시각은 1분 뒤 풀리고, 새 키는 마지막으로 보낸 지 90초 뒤에만 쓴다
- **규모·범위**: 운영자 환불 대상은 드물다. 목록은 `(status, created_at, id)` 인덱스로 읽는다
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·데이터 모델·상태 전이에 닿는다. `spec.md`에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 위반 없음.
  - 토스 호출은 트랜잭션 밖의 `RetryRefundUseCase`가 하고, 상태 전이는 `RefundService`의 메서드 단위 트랜잭션에서 한다(`package-structure.md`).
  - 낙관 락 충돌은 tx 안에서 던지고 usecase가 tx 밖에서 다시 하거나 물러난다(`optimistic-lock.md`).
  - 이유 판정과 1분 경계는 도메인(`RefundReviewCode`, `RefundRecheckPolicy`, `RefundPostProcessPolicy`)에 둔다(ddd `state-or-time-rule-in-domain`).
  - 새 컬럼은 Flyway V20으로 더하고 enum은 `@JdbcTypeCode(SqlTypes.VARCHAR)`로 매핑한다(`persistence.md`).
  - 새 오류 코드는 `PaymentErrorCode`에 계약 이름으로 둔다(`exception.md`).
- **트랜잭션 경계 점검**: 토스 조회·취소는 어떤 트랜잭션 안에서도 부르지 않는다. 집기와 보내기 직전 확인을 각각 따로 커밋하고, 운영자 환불이 아닌 쓰기와 경합에 지면 그 전이를 새로 읽은 행으로 다시 한다.
- **시나리오 충족 점검**: `verification.md`의 시나리오를 이 설계로 모두 확인할 수 있다. 처리 중 멈춤(F02-SCN-047)은 DB에 운영자 환불 시작 시각을 남긴 행을 만들어 본다.

## 구조 결정

- `payment` 모듈 안에서 끝난다. 관리자 API(`AdminRefundController`)와 두 usecase를 더하고, `Refund`에 운영자 환불 전이와 두 컬럼을 더하며, 넘긴 뒤 조회를 지운다.
- 상세는 `architecture.md`, 모델과 전이는 `data-model.md`, 스키마는 `db-schema.md`, 결정은 `adr.md`.
- API 형태는 가져온 `upstream/openapi.yaml`을 따른다. 루트 `docs/api-spec.md`는 Root Sync에서 갱신한다.
- 토스 어댑터를 바꾸므로 phase 1이 끝나면 phase 2 전에 사용자 확인을 받아 `./gradlew sandboxTest`를 돌린다(`docs/conventions/testing.md` '태그 규칙'). 결제 키는 사용자가 결제창 인증으로 새로 받는다. 통과하기 전에는 phase 2를 시작하지 않는다.
- Root Sync에서 `docs/payment-gateway/toss-sandbox.md`에 2026-12-17 측정(잰 날, 원본 기록, `refundableAmount`를 실은 취소의 결과)을 더한다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md`
- [x] `data-model.md`
- [x] `db-schema.md`
- [ ] `api-spec.md` — 가져온 `openapi.yaml`과 계약이 정한다
- [x] `adr.md`
- [ ] `research.md` — 새 의존성 없음

## Phase 구성 *(필수)*

운영자 환불 API는 바뀐 환불 모델·토스 어댑터 위에 선다. 모델을 바꾸고 넘긴 뒤 조회를 지운 시점에 기존 환불 흐름이 그대로인지 한 번 확인하고 간다.

- **`1-foundation`**: 넘긴 뒤 조회 삭제, 마이그레이션, 까닭·이유·환불 거절 사유·마지막 답의 뜻, 서버가 보내지 않은 취소 판별, 알림 문구. 이 phase 끝에 "넘어간 환불을 어떤 배치도 집지 않고, 넘길 때 이유·환불 거절 사유가 남으며, 기존 환불 테스트가 통과한다"가 검증된다.
- **`2-admin-api`**: 목록과 운영자 환불 API, 운영자 환불의 집기·보내기 직전 확인·반영, 동시성. 이 phase 끝에 "가져온 시나리오와 플랫폼 시나리오가 API 통합 테스트와 동시성 테스트로 통과한다"가 검증된다.

## 복잡도·예외 기록

해당 없음.
