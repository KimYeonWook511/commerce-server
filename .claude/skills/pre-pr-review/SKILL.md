---
name: pre-pr-review
description: PR을 만들기 직전에 develop 대비 전체 diff를 한 번 리뷰하고, 지적마다 처리를 정해 PR 본문의 "pre-PR 리뷰" 절을 채우는 skill. "PR 올리기 전에 리뷰", "pre-PR 리뷰", "pre-pr-review", PR을 만들려는 때 쓴다. PR을 연 뒤 달린 리뷰 코멘트 처리는 pr-review-resolve skill이다.
---

# pre-PR 리뷰

규칙은 `docs/conventions/review.md`의 "pre-PR 리뷰"에 있다. 이 skill은 그 순서대로 실행한다. PR 본문에 이 리뷰의 기록이 없으면 `gh pr create`는 hook이, 머지는 CI의 `risk-gate`가 막는다.

---

## 1. 범위를 정한다

`/code-review`는 대상을 주지 않으면 `origin/HEAD`(GitHub 기본 브랜치)와 HEAD의 diff에 커밋 안 된 변경까지 더해 리뷰한다. 그래서 두 가지를 맞춘다.

1. 작업 트리가 깨끗해야 한다. 커밋 안 된 변경이 있으면 커밋할지 사용자에게 묻는다.
2. `origin/HEAD`가 `origin/develop`이어야 한다. 이 저장소의 GitHub 기본 브랜치는 develop인데, 로컬에 `origin/HEAD`가 없으면 `/code-review`가 `main`과 비교해 develop에 이미 들어간 변경까지 리뷰한다.

```bash
git status --short
git fetch origin develop
[ "$(git rev-parse --abbrev-ref origin/HEAD 2>/dev/null)" = origin/develop ] || git remote set-head origin --auto
git log --oneline origin/develop..HEAD
git diff --stat origin/develop...HEAD
```

지금 HEAD가 "리뷰한 커밋"이다. 해시를 적어 둔다.

---

## 2. 테스트와 문서 검사

1. 바뀐 범위에 맞는 테스트를 돌린다. 고르는 기준은 `docs/conventions/testing.md`와 PR 템플릿의 "테스트" 항목이다.
2. 바뀐 문서(md·skill 문서)가 있으면 `doc-review` skill로 검사하고 고칠 것을 고친다. 고쳤으면 커밋하고 "리뷰한 커밋"을 새 HEAD로 바꾼다.

---

## 3. `/code-review`를 돌린다

강도는 review.md "pre-PR 리뷰"의 3번을 따른다. 강도를 적지 않으면 마지막으로 쓴 강도를 다시 쓰므로 항상 적는다. 대상은 적지 않는다. 1단계에서 맞춘 develop 대비 diff를 리뷰한다.

```
/code-review medium
```

---

## 4. 지적마다 처리를 정한다

결정의 종류, 기록하는 법, 다시 리뷰해야 할 때는 review.md의 "지적 처리"를 따른다. 고칠 것은 사용자와 정한 뒤 고친다.

---

## 5. PR 본문의 "pre-PR 리뷰" 절을 채운다

PR 템플릿의 `## pre-PR 리뷰` 절을 아래 모양으로 채운다. hook과 CI는 `리뷰한 커밋:` 뒤의 해시가 이 브랜치의 커밋인지 확인한다. hook은 `--body`에 직접 쓴 본문과 `--body-file` 파일만 읽으므로, PR은 둘 중 하나로 만든다.

```markdown
## pre-PR 리뷰

- 리뷰한 커밋: a1b2c3d
- 강도: medium

| 지적 | 결정 | 근거 |
| --- | --- | --- |
| `OrderService`에서 재고 복구가 취소 트랜잭션 밖에 있음 | 고침 (e4f5a6b) | |
| 승인 전에 커밋하는 순서가 이상함 | 안 고침 | 결제사 호출 전에 결정을 남기는 설계다. `docs/adr/…` |
| 로그 키 이름이 도메인마다 다름 | issue #412 | 이 PR 범위 밖 |
```

지적이 없었으면 표 대신 `- 지적 없음`을 적는다. "테스트"·"확인" 절도 2단계 결과로 채운다.
