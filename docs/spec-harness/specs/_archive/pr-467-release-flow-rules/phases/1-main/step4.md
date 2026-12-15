# Step 4 — deploy-conventions-doc

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영 배포 절차(버전, release·hotfix, 충돌, 태그, CD 다시 실행)를 새 `docs/conventions/deploy.md` 한 곳에, 모든 PR의 종류별 base·제목·머지 방식을 `pull-request.md` 한 곳에 모은다. 보호 문장을 지금의 ruleset에 맞춘다.

문서마다 답하는 질문은 하나다. `branch.md`는 어떤 브랜치를 어디서 따서 어디로 보내나, `pull-request.md`는 PR 하나를 어떻게 만들고 머지하나, `deploy.md`는 운영에 어떻게 내보내나.

## 관련 문서

- `docs/spec-harness/specs/release-flow-rules/spec.md` — FR-001~005, FR-010, FR-012~014, Edge Cases, Clarifications
- `docs/spec-harness/specs/release-flow-rules/scenarios.md` — SCN-014~022
- `docs/spec-harness/specs/release-flow-rules/plan.md` — "문서"
- `CLAUDE.md` — "보호 장치" 절, "작업별로 따를 문서" 표, "문서 작성" 절(서식 규칙)
- `docs/conventions/branch.md` — 브랜치 표, 보호 문장, "배포 (release)"·"긴급 수정 (hotfix)" 절
- `docs/conventions/pull-request.md` — 전체(첫 목록의 base·제목 문장, "머지" 절의 squash 명령과 release·hotfix 문단)
- `.github/workflows/cd.yml`, `.github/workflows/deploy-version-check.yml`, `.github/scripts/deploy-version.sh` — 앞 step에서 만든 동작. 문서는 이 동작대로 쓴다

## 검증 대상

- SCN-014 보호 문장이 ruleset 설정과 같다 (FR-001, SC-001)
- SCN-015 `deploy.md`가 버전 정하는 법을 말한다 (FR-003, SC-001)
- SCN-016 `deploy.md`가 release 수정·충돌·머지 뒤 실패를 말한다 (FR-002, FR-013, SC-001)
- SCN-017 hotfix 브랜치 이름이 모든 문서에서 `hotfix/<버전>`이다 (FR-004, SC-001)
- SCN-018 `pull-request.md`가 PR 종류별 제목과 머지 방식을 정하고 `--delete-branch` 예외가 없다 (FR-005, SC-001)
- SCN-020 태그는 CD만 붙이고 실패하면 번호를 건너뛴다고 말한다 (FR-010, SC-001)
- SCN-021 `deploy.md`가 CD 실행과 다시 실행 버튼을 풀어 말한다 (FR-012, SC-001)
- SCN-022 배포 절차는 `deploy.md`에, PR 제목·머지 방식은 `pull-request.md`에만 있다 (FR-014, SC-001)

문장이 처음 읽는 사람에게 바로 읽히는지는 PR 전에 `doc-review` skill로 확인한다. 아래 AC는 들어가야 할 내용과 빠져야 할 내용을 확인한다.

## 구현 지시

### 지금 ruleset 설정 (문서에 이대로 쓴다)

| ruleset | 막는 것 | 필수 검사 | 허용 머지 방식 | 그 밖 |
| --- | --- | --- | --- | --- |
| `main` | 삭제, force push, PR 없이 바꾸기 | 단위/슬라이스 테스트, 통합 테스트 | merge commit | |
| `develop` | 삭제, force push, PR 없이 바꾸기 | 단위/슬라이스 테스트, 통합 테스트 | merge commit, squash | |
| `release/**` | 삭제, force push, PR 없이 바꾸기 | 단위/슬라이스 테스트, 통합 테스트 | merge commit, squash | PR 브랜치가 release 최신을 담아야 머지된다 |
| `hotfix/**` | 삭제, force push | 없음 | (PR 없이 push 가능) | |

우회할 수 있는 사람은 없다(관리자 포함).

### `docs/conventions/deploy.md` (새 문서)

제목 `# 운영 배포 컨벤션`. `##` 절 사이에 `---`를 넣는다. 문체는 `~한다`. 아래 내용을 담되 문장은 필요한 만큼만 쓴다. PR의 제목과 머지 방식(squash·merge commit)과 머지 명령은 적지 않고 [pull-request.md](pull-request.md)를 가리킨다. worktree 만드는 법은 `branch.md`를 가리킨다.

1. **버전**
   - SemVer `MAJOR.MINOR.PATCH`. 기준은 API 계약(`docs/api-spec.md`): 호환되지 않게 바뀌면 MAJOR, 호환되는 기능이 더해지면 MINOR, 호환되는 수정만 있으면 PATCH.
   - 첫 배포 버전은 `1.0.0`.
   - hotfix는 main에 마지막으로 머지된 release·hotfix 버전에서 PATCH를 하나 올린다.
   - agent가 이 기준으로 버전을 제안하고 사용자가 확인한다.
2. **release 절차**
   - develop에서 `release/<버전>`을 딴다(worktree는 `branch.md`의 "worktree"를 따른다).
   - 배포 전에 고칠 것은 release에서 딴 작업 브랜치에서 고쳐 base `release/<버전>` PR로 넣는다. release 브랜치는 ruleset상 PR로만 바뀐다. 새 기능은 넣지 않는다.
   - base `main` PR을 올린다. "배포 버전 검사"가 제목과 버전을, CI가 테스트를 본다.
   - CI와 배포 버전 검사가 통과하면 머지한다.
   - release에서 고친 것이 있으면 base `develop` PR을 올려 머지한다.
   - 각 PR의 제목과 머지 방식은 `pull-request.md`를 따른다는 문장을 이 절 첫머리에 한 번 둔다.
3. **hotfix 절차**
   - main에서 `hotfix/<버전>`을 딴다.
   - 고친 뒤 base `main` PR을 올려 머지한다.
   - 같은 브랜치에서 base `develop` PR을 올려 머지한다. develop에도 같은 수정이 들어가야 다음 배포에서 되살아나지 않는다.
4. **충돌**
   - release → main PR에서 GitHub가 충돌로 머지를 막으면 release 쪽에서 푼다. release에서 작업 브랜치를 따서 main을 합치고 충돌을 푼 뒤 base `release/<버전>` PR로 넣는다.
   - hotfix 브랜치는 PR 없이 push할 수 있어 main을 바로 합쳐 push한다.
5. **배포와 태그**
   - main에 머지되면 CD가 CI(두 테스트) → main 최신 확인 → 배포 → 버전 태그 순으로 돈다.
   - 배포에 성공하면 CD의 "버전 태그" job이 머지 커밋 제목에서 버전을 읽어 그 커밋에 `v<버전>` 태그와 GitHub Release를 만든다. Release 노트는 직전 Release 뒤로 머지된 PR 목록이다. 태그는 CD만 붙인다. 사람도 agent도 손으로 붙이지 않는다.
   - 배포되지 않은 머지 커밋에는 태그가 생기지 않고 그 버전 번호는 건너뛴다.
   - 태그 job이 GitHub 응답 오류처럼 잠깐 생긴 문제로 실패하면 아래 "Re-run failed jobs"로 태그 job만 다시 돌린다. 제목에서 버전을 읽지 못했거나 같은 태그가 다른 커밋에 있어 실패하면 운영은 그대로 두고, 태그 없이 그 번호를 건너뛴다.
6. **CD 다시 실행과 머지 뒤 실패**
   - main에 push될 때마다 CD 워크플로가 한 번 돌고, 그 결과가 GitHub Actions 탭의 CD 목록에 한 줄로 남는다(GitHub 용어로 workflow run). 그 줄을 열면 같은 커밋으로 다시 돌리는 "Re-run jobs" 버튼이 있고, 누르면 "Re-run failed jobs"(실패한 job과 그 뒤 job만)와 "Re-run all jobs"(전부)가 나온다. 다시 실행은 실패(빨강)로 끝난 줄에서 "Re-run failed jobs"로만 한다. 예: 테스트가 우연히 실패했거나, 배포 중 서버 접속이 끊겼을 때. "Re-run all jobs"나 성공(초록)으로 끝난 줄의 다시 실행은 이미 성공한 배포까지 다시 빌드하고 배포하느라 운영 서버가 몇 초 멈춘다.
   - 머지 뒤 CD 테스트가 실패해 main이 운영보다 앞선 채 배포되지 않으면, 우연한 실패는 다시 돌리고, 코드가 깨졌으면 agent가 사용자에게 어떻게 할지 묻는다.

### `docs/conventions/branch.md`

- 브랜치 표: 열 이름을 "따는 곳 → 보내는 곳"으로 바꾸고 `(squash)`·`(merge commit)` 표기를 뺀다. 머지 방식은 `pull-request.md` 한 곳에 둔다. `hotfix/<name>`을 `hotfix/<버전>`으로 고친다. `main` 행의 CD 설명은 그대로 둔다. 작업 브랜치 행 다음에 "release 수정 브랜치(release에서 딴 작업 브랜치) | 배포 전 release에 넣는 수정, release에 main 합치기 | `release/<버전>` → `release/<버전>`" 행을 더한다. 이름은 작업 브랜치 이름 규칙을 따른다.
- 표 아래 보호 문장을 위 ruleset 설정으로 바꾼다. 표로 쓰든 문장으로 쓰든 위 표의 "막는 것"·"필수 검사"·"그 밖" 내용과 같아야 한다. "허용 머지 방식" 열은 옮기지 않는다(머지 방식은 `pull-request.md` 한 곳에 둔다). 머지 방식과 명령은 `pull-request.md`를 가리키는 지금 문장을 남긴다.
- "배포 (release)"·"긴급 수정 (hotfix)" 절을 지우고, 브랜치 표 근처에 release·hotfix를 따고 배포하는 절차는 [deploy.md](deploy.md)에 있다는 한 문장을 둔다.
- 작업 브랜치 이름 절은 그대로 둔다.
- worktree 절: 명령 아래에 "release 수정 브랜치는 `develop` 자리에 `origin/release/<버전>`을, hotfix는 `origin/main`을 쓴다"는 한 줄을 더한다. 그 밖은 그대로 둔다.

### `CLAUDE.md`

- "보호 장치" 절 첫 줄을 바꾼다. 예: "`main`·`develop`·`release/**`는 GitHub ruleset이 PR로만 바꿀 수 있게 막고, `hotfix/**`까지 넷 모두 삭제와 force push를 막는다. 우회할 수 있는 사람은 없다." 둘째 줄(`permissions.deny`)은 그대로 둔다.
- "spec-harness" 절의 "새로 시작하는 작업은 작아도 spec-harness의 `run` skill로 한다" 줄 다음에 한 줄을 더한다: "release·hotfix 브랜치와 release 수정 브랜치의 작업은 `run` skill로 하지 않고 `docs/conventions/deploy.md`를 따른다. `run` skill은 develop에서 브랜치를 따기 때문이다."
- "작업별로 따를 문서" 표에서 "브랜치·worktree 생성" 행 다음에 `| 운영 배포(release·hotfix) | \`docs/conventions/deploy.md\` |` 행을 더한다.

### `docs/conventions/pull-request.md`

모든 PR의 종류별 base·제목·머지 방식을 이 문서 한 곳에 둔다.

- "제목과 본문" 절의 첫 두 줄(작업 브랜치 base 문장, 제목 `<type>: <요약>` 문장)을 아래 표로 바꾼다. 표 이름은 "PR 종류"처럼 짧게 한다. `<type>: <요약>`의 작성 규칙(타입은 `commit.md`, 명사형, 마침표 없음, 50자 이내, 예시)은 표 아래에 그대로 남긴다. 본문·`@codex`·draft·pre-PR 리뷰 줄은 그대로 둔다.

  | PR | head → base | 제목 | 머지 방식 |
  | --- | --- | --- | --- |
  | 작업 브랜치 | 작업 브랜치 → `develop` | `<type>: <요약>` | squash |
  | release 수정 | release에서 딴 작업 브랜치 → `release/<버전>` | `<type>: <요약>` | squash |
  | release에 main 합치기 | release에서 딴 작업 브랜치(main을 합침) → `release/<버전>` | `Merge main into release/<버전>` | merge commit |
  | release·hotfix | `release/<버전>`·`hotfix/<버전>` → `main`·`develop` | `Merge <브랜치> into <base>` (예: `Merge release/1.4.0 into main`) | merge commit |

- 표 아래에 짧게 이유를 둔다.
  - merge commit으로 머지하는 PR을 squash로 머지하면 커밋이 새로 만들어져 git이 같은 커밋으로 알아보지 못하고, 다음 배포나 다음 합치기에서 같은 충돌이 다시 난다.
  - main으로 가는 PR 제목은 CD가 태그에 붙일 버전을 읽는 데 쓰고, "배포 버전 검사"가 머지 전에 형식과 버전을 본다.
  - 배포 순서는 [deploy.md](deploy.md)에 있다.
- "머지" 절: squash 명령 앞 문장을 "squash로 머지하는 PR"로 고친다. "develop이 앞서 있어 머지가 막히면 `gh pr update-branch`" 문장은 base가 앞서 있을 때로 넓힌다(`release/**`는 PR 브랜치가 release 최신을 담아야 머지된다).
- "머지" 절의 release·hotfix 문단은 "merge commit으로 머지하는 PR은 아래 명령으로 머지한다" 한 문장과 지금의 merge commit 명령 블록만 남긴다. "hotfix 브랜치는 develop PR까지 머지한 뒤 지우므로 `--delete-branch`를 붙이지 않는다." 문장과 squash 충돌 설명은 지운다(이유는 위 표 아래로 옮겼다).

## 주의사항

- 하지 마라: `git tag`·`git push origin v…` 같은 태그 명령을 어느 문서에든 남기기. 이유: 태그는 CD가 붙이고, 손으로 붙이면 배포되지 않은 커밋에 붙을 수 있다.
- 하지 마라: release·hotfix 절차를 `branch.md`나 `pull-request.md`에, PR 제목·머지 방식을 `deploy.md`나 `branch.md`에 다시 쓰기. 이유: 같은 규칙이 두 곳에 있으면 고칠 때 갈라진다. 정본은 절차가 `deploy.md`, PR 규칙이 `pull-request.md`다.
- 하지 마라: 머지된 ADR(`docs/adr/`)과 `_archive`를 고치기. 이유: 머지된 작업 기록은 고치지 않는다. 옛 ADR의 대체 표시는 Root Sync 단계가 한다.
- 하지 마라: 다른 저장소의 이름·내용을 근거로 쓰기, 문서에 시나리오·요구사항 ID를 쓰기. 이유: 이 저장소만 보고 읽혀야 하고, spec은 작업 뒤 보관된다.
- 하지 마라: 작업 당시 이력("이번에 바꿨다", PR 번호)을 문서에 쓰기. 이유: 규칙 문서는 지금 규칙만 담는다.

## Acceptance Criteria

```bash
test -f docs/conventions/deploy.md
# 보호 문장이 ruleset 기준이다
# expect: 1
grep -rqF 'branch protection' CLAUDE.md docs/conventions
grep -qF 'ruleset' CLAUDE.md
grep -qF 'ruleset' docs/conventions/branch.md
grep -F 'ruleset' docs/conventions/branch.md | grep -qF 'release/**'
grep -F 'ruleset' docs/conventions/branch.md | grep -qF 'hotfix/**'
grep -E 'release/\*\*|hotfix/\*\*' CLAUDE.md | grep -qE '삭제|force push'
# CLAUDE.md 표가 deploy.md를 가리킨다
grep -qE '^\| 운영 배포\(release·hotfix\) \| `docs/conventions/deploy\.md` \|$' CLAUDE.md
# branch.md에 배포 절차가 없고 deploy.md를 가리킨다
# expect: 1
grep -qE '^## (배포 \(release\)|긴급 수정 \(hotfix\))' docs/conventions/branch.md
grep -qF '(deploy.md)' docs/conventions/branch.md
grep -qF 'hotfix/<버전>' docs/conventions/branch.md
# branch.md: release 수정 브랜치 행과 worktree 시작점이 있고, 머지 방식은 적지 않는다
grep -E '^\|' docs/conventions/branch.md | grep -qF '`release/<버전>` → `release/<버전>`'
grep -qF 'origin/release/<버전>' docs/conventions/branch.md
# expect: 1
grep -qiE 'squash|merge commit' docs/conventions/branch.md
# CLAUDE.md: release·hotfix 작업은 run skill로 하지 않는다
grep -E 'release' CLAUDE.md | grep -F 'run' | grep -qF 'deploy.md'
# hotfix/<name>이 남은 문서가 없다(머지된 기록 제외)
# expect: 1
grep -rqF 'hotfix/<name>' CLAUDE.md AGENTS.md docs/conventions .claude .github
# 손으로 태그를 붙이는 명령이 없다
# expect: 1
grep -rqE 'git tag|git push origin v' docs/conventions CLAUDE.md
# deploy.md: 버전 기준
grep -qF 'SemVer' docs/conventions/deploy.md
grep -qF 'docs/api-spec.md' docs/conventions/deploy.md
grep -q 'MAJOR' docs/conventions/deploy.md
grep -q 'MINOR' docs/conventions/deploy.md
grep -qF '1.0.0' docs/conventions/deploy.md
grep -qF 'hotfix/<버전>' docs/conventions/deploy.md
grep -E '제안' docs/conventions/deploy.md | grep -qE '확인'
# deploy.md: release 수정, 충돌, 머지 뒤 실패
grep -qF 'release/<버전>' docs/conventions/deploy.md
# deploy.md는 PR 제목·머지 방식을 적지 않고 pull-request.md를 가리킨다
grep -qF '(pull-request.md)' docs/conventions/deploy.md
# expect: 1
grep -qiE 'squash|merge commit|Merge (main|release|hotfix|<)' docs/conventions/deploy.md
grep -qF '배포 버전 검사' docs/conventions/deploy.md
grep -E '사용자에게' docs/conventions/deploy.md | grep -qE '묻'
# deploy.md: CD가 태그와 Release를 만든다
grep -qF 'GitHub Release' docs/conventions/deploy.md
grep -qF '버전 태그' docs/conventions/deploy.md
# deploy.md: CD 실행과 다시 실행 버튼
grep -qF 'workflow run' docs/conventions/deploy.md
grep -qF 'Re-run jobs' docs/conventions/deploy.md
grep -qF 'Re-run failed jobs' docs/conventions/deploy.md
grep -qF 'Re-run all jobs' docs/conventions/deploy.md
# deploy.md: 태그는 CD만 붙이고 실패하면 번호를 건너뛴다
grep -E '건너뛴' docs/conventions/deploy.md | grep -q '태그'
# deploy.md 서식: ## 절 사이에 구분선이 있다
test "$(grep -c '^---$' docs/conventions/deploy.md)" -ge "$(( $(grep -c '^## ' docs/conventions/deploy.md) - 1 ))"
# pull-request.md: 제목 규칙이 있고 --delete-branch 예외 문장이 없다
grep -qF 'Merge <브랜치> into <base>' docs/conventions/pull-request.md
grep -qF 'Merge main into release/<버전>' docs/conventions/pull-request.md
grep -F 'Merge main into release/<버전>' docs/conventions/pull-request.md | grep -qF 'merge commit'
grep -E '<type>: <요약>' docs/conventions/pull-request.md | grep -F 'release/<버전>' | grep -qF 'squash'
grep -qE '^\|.*`develop`.*<type>: <요약>.*squash' docs/conventions/pull-request.md
grep -qF '(deploy.md)' docs/conventions/pull-request.md
# expect: 1
grep -qF -- '`--delete-branch`를 붙이지 않는다' docs/conventions/pull-request.md
# 머지된 ADR과 보관 폴더는 바꾸지 않는다
test -z "$(git diff origin/develop --name-only -- docs/adr docs/spec-harness/specs/_archive)"
```
