# Step 3 — pre-pr-hook-release-hotfix

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

release·hotfix 브랜치에서 develop으로 가는 PR은 pre-PR 리뷰 없이 만들 수 있게 hook과 리뷰 규칙 문서를 고친다. 작업 브랜치의 develop PR은 지금처럼 리뷰 기록이 없으면 막는다.

## 관련 문서

- `docs/spec-harness/specs/release-flow-rules/spec.md` — FR-006, FR-007, SC-002
- `docs/spec-harness/specs/release-flow-rules/scenarios.md` — SCN-011, SCN-012, SCN-019
- `docs/spec-harness/specs/release-flow-rules/plan.md` — "pre-PR 리뷰 hook"
- `.claude/hooks/require-pre-pr-review.py` — 바꿀 hook. `base_of`, `short_base`, `VALUE_OPTIONS`가 옵션을 읽는 방식을 따른다
- `docs/conventions/review.md` — "pre-PR 리뷰" 절과 "기록과 확인" 절

## 검증 대상

- SCN-011 release·hotfix 브랜치의 develop PR은 리뷰 기록 없이 만들어진다 (FR-007, SC-002)
- SCN-012 작업 브랜치의 develop PR은 리뷰 기록이 없으면 막힌다 (FR-007, SC-002)
- SCN-019 `review.md`가 release·hotfix의 develop PR을 pre-PR 리뷰에서 뺀다 (FR-006, SC-001)

## 구현 지시

이 hook에는 테스트 파일이 없다. 시나리오는 아래 AC에서 임시 git 저장소를 만들고 hook에 PreToolUse 입력(JSON)을 넣어 확인한다. 막으면 표준 출력에 `"permissionDecision": "deny"`가 나오고, 통과하면 아무것도 출력하지 않는다.

1. `gh pr create` 명령의 head를 읽는 함수를 더한다.
   - `--head <값>`, `--head=<값>`, `-H <값>`, `-H<값>`, 그리고 `-dH <값>`처럼 묶은 짧은 옵션에서 읽는다. 값을 받는 다른 옵션의 값 안에 든 `-H`는 head로 읽지 않는다. `base_of`·`short_base`와 같은 방식으로 단어를 훑는다.
   - 값이 `<owner>:<브랜치>`면 `:` 뒤만 쓴다.
   - 적지 않았으면 명령이 도는 폴더의 현재 브랜치(`git branch --show-current`)를 쓴다. 이 폴더는 지금 `check`에 넘기는 `cwd`와 같다(`cd`를 따라간 경로).
2. `scan`에서 base가 develop이고 head가 `release/`나 `hotfix/`로 시작하면 `check`를 부르지 않는다. 그 밖은 지금처럼 `check`를 부른다.
3. 따옴표가 맞지 않아 명령을 나누지 못하는 경로(`except ValueError`)에서도, 현재 브랜치가 `release/`·`hotfix/`로 시작하면 `check`를 부르지 않는다. 그 밖은 지금처럼 검사한다.
4. 파일 맨 위 설명(docstring)에 release·hotfix 브랜치는 검사하지 않는다는 한 줄을 더한다.
5. `docs/conventions/review.md`를 고친다.
   - "pre-PR 리뷰" 절 첫 문단: release·hotfix 브랜치에서 develop으로 가는 PR과 base가 `release/**`인 PR(release에 넣는 수정, `Merge main into release/<버전>`)은 대상이 아니라고 쓴다. 이 PR들은 pre-PR 리뷰를 거치지 않고 PR을 연 뒤의 Codex 리뷰와 risk score가 본다고 쓴다. "이미 리뷰됐다"는 이유는 쓰지 않는다. 기존 main 대상 문장과 한 문단으로 합쳐도 된다.
   - "기록과 확인" 절 hook 설명: head가 `release/`·`hotfix/`인 PR은 검사하지 않고 통과시킨다고 더한다. head는 `--head` 옵션이나 지금 브랜치로 정한다.
   - 그 밖의 문장은 바꾸지 않는다.

## 주의사항

- 하지 마라: base가 main인 PR을 검사하게 바꾸기. 이유: 지금도 검사하지 않고, release·hotfix의 main PR은 리뷰 대상이 아니다.
- 하지 마라: head를 읽지 못했을 때(현재 브랜치가 비거나 git이 실패할 때) 통과시키기. 이유: 판정할 수 없으면 지금처럼 검사해야 리뷰 없이 PR이 나가지 않는다.
- 하지 마라: `release`·`hotfix`라는 글자가 들어 있기만 하면 통과시키기(예: `feature/release-note`). 이유: 브랜치 이름이 그 접두어로 시작할 때만 release·hotfix 브랜치다.
- 하지 마라: hook 주석에 시나리오·요구사항 ID를 쓰기. 이유: spec은 작업 뒤 보관되고 코드만 남는다.

## Acceptance Criteria

```bash
python3 -m py_compile .claude/hooks/require-pre-pr-review.py
# 지금 브랜치가 release·hotfix면 리뷰 기록 없이 통과한다
t=$(mktemp -d) && git -C "$t" init -q -b release/1.3.0 && test -z "$(printf '{"tool_input":{"command":"gh pr create --base develop --title t --body b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
t=$(mktemp -d) && git -C "$t" init -q -b hotfix/1.3.1 && test -z "$(printf '{"tool_input":{"command":"gh pr create --title t --body b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
# --head·-H로 release·hotfix를 적으면 통과한다
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && test -z "$(printf '{"tool_input":{"command":"gh pr create --base develop --head release/1.3.0 -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && test -z "$(printf '{"tool_input":{"command":"gh pr create -B develop -H hotfix/1.3.1 -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && test -z "$(printf '{"tool_input":{"command":"gh pr create --head=owner:release/1.3.0 -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
# cd로 release worktree에 들어가 만들어도 통과한다
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && git -C "$t" -c user.name=t -c user.email=t@t -c commit.gpgsign=false commit -q --allow-empty -m x && git -C "$t" worktree add -q "$t/w" -b release/1.3.0 && test -z "$(printf '{"tool_input":{"command":"cd w && gh pr create -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
# 작업 브랜치는 리뷰 기록이 없으면 막힌다
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && printf '{"tool_input":{"command":"gh pr create --base develop -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
t=$(mktemp -d) && git -C "$t" init -q -b feature/release-note && printf '{"tool_input":{"command":"gh pr create -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
# release 브랜치에 있어도 head를 작업 브랜치로 적으면 막힌다
t=$(mktemp -d) && git -C "$t" init -q -b release/1.3.0 && printf '{"tool_input":{"command":"gh pr create --head feature/y -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
# 다른 옵션의 값 안에 든 -H는 head로 읽지 않는다
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && printf '{"tool_input":{"command":"gh pr create -t \\"-H release/1.3.0\\" -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
# git 저장소가 아니라 지금 브랜치를 읽지 못하면 지금처럼 검사해 막는다
t=$(mktemp -d) && printf '{"tool_input":{"command":"gh pr create -t t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
# 따옴표가 맞지 않는 명령도 release 브랜치면 통과하고 작업 브랜치면 막힌다
t=$(mktemp -d) && git -C "$t" init -q -b release/1.3.0 && test -z "$(printf '{"tool_input":{"command":"gh pr create -t \\"t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py)"
t=$(mktemp -d) && git -C "$t" init -q -b feature/x && printf '{"tool_input":{"command":"gh pr create -t \\"t -b b"},"cwd":"%s"}' "$t" | python3 .claude/hooks/require-pre-pr-review.py | grep -q '"deny"'
# review.md가 release·hotfix의 develop PR을 빼고 hook이 통과시킨다고 말한다
grep -E 'release·hotfix' docs/conventions/review.md | grep -q 'develop'
grep -F 'release/**' docs/conventions/review.md | grep -qE 'Codex|risk score'
grep -E 'hook' docs/conventions/review.md | grep -qE 'release/.*hotfix/|release·hotfix'
```
