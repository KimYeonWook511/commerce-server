# 위험 명령은 hook이 아니라 permissions.deny와 서버 보호로 막는다

- Status: accepted
- Date: 2026-11-18

## Context

보호 브랜치(`main`·`develop`)를 지키려고 Bash 명령을 검사하는 PreToolUse hook을 Claude Code용과 Codex용으로 따로 두고 있었다. hook은 "지금 브랜치가 보호 브랜치인가"를 명령 문자열에서 추측해야 해서 worktree, 다른 저장소, 경로 변수에서 판정이 틀렸다. 남아 있는 대화 기록의 차단 15건이 모두 막을 필요가 없던 경우였고, 판정을 고치느라 구현이 테스트를 빼고도 860줄로 커졌다.

한편 보호 브랜치로의 push와 PR 없는 머지는 GitHub branch protection이 이미 막는다. PR 필수에 관리자 예외가 없고, force push와 삭제가 금지돼 있다.

## Decision

**정책 hook을 없앤다.** 브랜치 상태를 봐야 하는 보호는 서버에 맡긴다.

**되돌릴 수 없는 로컬 명령은 `.claude/settings.json`의 `permissions.deny`로 막는다.** 대상은 `git reset --hard`, force push(`--force`·`-f`), `rm -rf`다. deny는 명령 모양만 보므로 브랜치와 무관하게 어디서나 막고, bypass 모드에서도 지켜진다.

**`git restore`·`git checkout -- <파일>`은 막지 않는다.** 지정한 파일만 되돌리는 명령이라 사용자가 요청하면 바로 처리되는 편이 낫다.

### 검토했으나 채택하지 않은 안

**hook을 고쳐 계속 쓰는 안.** 판정 오류는 셸 문법을 hook 안에서 다시 해석해야 하는 구조에서 나온다. 고칠 때마다 다른 빈틈이 생겼고, 그 빈틈이 막으려던 사고는 서버가 이미 막는다.

## Consequences

- 피처 브랜치에서도 force push와 `rm -rf`가 막힌다. 필요하면 사용자가 직접 실행한다.
- deny는 `bash -c "..."`, `/bin/rm`, `git -C . push` 같은 형태를 잡지 못한다. 막으려는 것은 실수라 이 한계는 감수한다.
- 로컬에서 보호 브랜치에 커밋하는 것은 더 이상 미리 막지 않는다. push 단계에서 서버가 거절하고, push 전이면 되돌릴 수 있다.
