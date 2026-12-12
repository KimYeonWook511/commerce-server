# Step 2 — toss-cancel-sandbox

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

토스 테스트 환경을 실제로 불러 취소 요청 모양과 대표 오류 코드의 갈래를 확인하는 sandbox 테스트를 준비한다. 이 테스트는 PR을 올리기 전에 돌린다. 먼저 사용자 확인을 받고, 새 결제 키를 넣고 스위치를 켠 채 돌린다. 건너뛴 테스트가 0개일 때만 결과를 기록한다(`plan.md` '기술 맥락'의 sandbox 확인).

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/conventions/testing.md` — '태그 규칙'의 'task와 CI' 절 전체
- `docs/payment-gateway/toss-sandbox.md` — 기존 sandbox 측정과 `TossPayments-Test-Code` 사용법, 결과를 더하는 법
- 기존 `sandbox` 태그 테스트 — 구조

## 검증 대상

- P-SCN-001 토스 테스트 환경에서 전액·부분 취소와 같은 키 재전송이 정한 모양으로 성립하고, 응답 `cancels[]`에서 이 환불의 결제사 취소가 갈린다 (P-FR-003, P-FR-005)
- P-SCN-002 중 취소될 수 없음과 인증 실패 대표 코드를 `TossPayments-Test-Code` 헤더로 확인한다 (P-FR-004)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. 기존 sandbox 테스트 구조를 따라 `sandbox` 태그 테스트를 더한다. 결제창 인증으로 받은 카드 결제 키로 승인한 뒤 전액 취소, 부분 취소, 같은 토스 멱등 키 재전송을 부른다.
3. 결제 키처럼 오래 가지 않는 값이 없으면 그 테스트만 `assumeTrue`로 건너뛴다. 승인·취소를 실제로 부르는 테스트는 환경변수 스위치 하나 뒤에 두고 기본값은 꺼 둔다.
4. 시크릿 키나 API URL 같은 자격증명이 없으면 건너뛰지 말고, 무엇이 없는지 단언 메시지에 담아 실패시킨다. 결제 키 없이 도는 오류 코드 확인은 스위치 밖에 둔다.
5. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: AC나 이 step 안에서 `./gradlew sandboxTest`를 돌리는 것. 이유: 토스 테스트 키가 필요하고, 키를 worktree로 옮기는 것은 사용자가 정한다.
- 하지 마라: 시크릿 키·결제 키 값을 테스트 코드·로그·단언 메시지에 쓰는 것. 이유: 키가 저장소나 로그에 남는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `GlobalExceptionHandler`·`CommonErrorCode`와 회원(member) 도메인을 고치는 것. 이유: 설계가 바꾸지 않기로 했고 이번 범위 밖이다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.

## Acceptance Criteria

```bash
./gradlew compileTestJava
./gradlew test
```
