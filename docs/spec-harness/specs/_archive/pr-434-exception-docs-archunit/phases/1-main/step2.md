# Step 2 — adr-readme

## 목표

`docs/adr/README.md`의 "대체를 적는 법"에 되살린 결정의 처리를 더한다.

## 관련 문서

- `docs/spec-harness/specs/exception-docs-archunit/spec.md` — FR-005

## 검증 대상

- SCN-006 되살린 결정 (FR-005)

## 구현 지시

1. 시나리오를 문서 글로 옮기는 것부터 한다. "그 줄에 대체됐다고 적힌 결정은 새 ADR에 옮기지 않는다." 바로 뒤에 "나중 결정이 되살렸으면 나중 결정의 내용으로 적는다."를 한 문장으로 더한다.

## 주의사항

- 하지 마라: 다른 문장이나 줄을 고치지 마라. 이유: 이 작업의 범위는 한 문장이다.

## Acceptance Criteria

```bash
grep -nF '그 줄에 대체됐다고 적힌 결정은 새 ADR에 옮기지 않는다. 나중 결정이 되살렸으면 나중 결정의 내용으로 적는다.' docs/adr/README.md
git diff --quiet origin/develop -- src build.gradle
```
