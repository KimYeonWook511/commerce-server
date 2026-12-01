# 인터뷰 기록 — 코드·ArchUnit과 다른 문서 세 개 고치기

- 일시 / 대상 저장소 상태: 2026-12-01 / 기존 문서 수정 (develop 438f91b, PR #433 머지 뒤)
- 축 점수: 목표 1.0 · 제약 1.0 · 완료 기준 0.9 · 기존 맥락 0.9 → 모호함 0.04

## 확정된 것

- 무엇을: `docs/conventions/exception.md`의 "예외의 노출 범위"·"기본 흐름 — find-first" 절을 ArchUnit과 코드에 맞춘다(issue #432). 다른 절과 어긋나지 않는지도 본다.
- 무엇을: `docs/adr/README.md` "대체를 적는 법"의 한 문장을 바꾼다. 바꿀 문장이 정해져 있다.
- 무엇을: `docs/architecture.md` 주문 취소 설명의 `order.cancel()`을 실제 호출에 맞춘다(`checkCancellable` → `planCancellation` → `applyCancellation`). 그 문장의 다른 부분이 틀렸으면 고치지 않고 알린다.
- exception.md "낙관 락" 절의 "횟수를 다 쓰면 도메인 예외로 바꾼다"도 고친다. 코드대로(원래 예외를 그대로 올려 409)로 정했다.
- 제약: `src/`, `build.gradle`, 기존 ADR, 나머지 컨벤션과 루트 문서는 바꾸지 않는다. ArchUnit 규칙도 바꾸지 않는다.
- 완료: 유효한 ADR과 exception.md가 무결성 위반을 어디서 잡는지 ArchUnit과 같은 말을 하고, application이 낙관 락 예외를 다뤄도 된다는 규칙이 남는다.
- PR에 `Closes #432`를 적는다.

## 드러난 가정

- 없음

## 남은 미확정

- `docs/architecture.md`를 구현 step에서 고칠지 Root Sync에서 고칠지
