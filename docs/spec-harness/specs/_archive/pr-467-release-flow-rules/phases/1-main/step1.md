# Step 1 — deploy-version-check

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

main으로 가는 PR의 제목과 버전을 머지 전에 검사한다. 버전 판정은 스크립트 하나에 두어, 다음 step의 CD 태그 job도 같은 판정을 쓰고 로컬에서 예시 값으로 돌려 볼 수 있게 한다.

## 관련 문서

- `docs/spec-harness/specs/release-flow-rules/spec.md` — FR-011, 제약사항, Edge Cases
- `docs/spec-harness/specs/release-flow-rules/scenarios.md` — SCN-006, SCN-008~010의 값
- `docs/spec-harness/specs/release-flow-rules/plan.md` — "버전 스크립트", "배포 버전 검사"
- `.github/workflows/ci.yml` — 워크플로 서식과 주석 말투 참고

## 검증 대상

- SCN-006 제목에서 버전을 읽지 못하면 실패한다 (FR-008, SC-003) — 이 step은 `parse`의 판정까지
- SCN-007 쓰기 권한은 태그 job에만 있다 (FR-009, SC-003) — 이 step은 새 워크플로가 `contents: read`인 것까지
- SCN-008 PR 제목과 커밋 제목은 환경 변수로만 셸에 들어간다 (FR-011, SC-003) — 이 step은 PR 제목과 브랜치 이름까지
- SCN-009 배포 버전 검사가 올바른 main PR을 통과시킨다 (FR-011, SC-005)
- SCN-010 배포 버전 검사가 틀린 main PR을 실패시킨다 (FR-011, SC-005)
- SCN-024 태그 job은 앞서 쓰인 가장 큰 버전보다 크지 않은 버전에 태그를 만들지 않는다 (FR-008, SC-003) — 이 step은 `above` 판정까지
- SCN-023 GitHub API를 읽지 못하면 태그가 없다고 보지 않는다 (FR-011, SC-005) — 이 step은 배포 버전 검사의 태그 목록까지

PR 화면에서 실제로 도는 것은 머지 뒤 첫 main PR에서 확인한다. 머지 전에는 아래 AC가 스크립트를 예시 값으로 돌린다.

## 구현 지시

이 저장소에는 워크플로를 실행해 보는 테스트가 없다. 시나리오의 값은 아래 AC에서 스크립트에 넣어 확인한다.

1. `.github/scripts/deploy-version.sh`를 만든다. bash 스크립트이고 실행 권한을 준다(`git update-index --chmod=+x`까지 해서 커밋에 남긴다).
   - `deploy-version.sh parse "<제목>"`: 제목이 `Merge release/<X.Y.Z> into main`이나 `Merge hotfix/<X.Y.Z> into main`이면 `X.Y.Z`만 한 줄로 출력하고 0으로 끝난다. 끝에 ` (#<숫자>)`가 붙은 제목도 받는다. GitHub가 머지 커밋 제목에 PR 번호를 붙이는 경우다. X·Y·Z는 0 이상의 정수다. 형식이 다르면 이유를 stderr에 남기고 1로 끝난다.
   - `check`와 `above`의 표준 입력은 "쓰인 버전" 목록이다. 한 줄에 하나씩 태그 이름이나 머지 커밋 제목이 온다. 배포 버전 검사는 태그만, 태그 job은 태그와 앞선 머지 커밋 제목을 넘긴다. `vX.Y.Z` 형식 태그와 `parse`가 받는 형식의 제목에서만 버전을 뽑고, 그 밖의 줄(`prod-…`, `v9.0.0-rc1`, `feat: …`)은 무시한다.
   - `deploy-version.sh above "<X.Y.Z>"`: 버전이 표준 입력에서 뽑은 버전 중 가장 큰 것보다 크면 0, 아니면 이유를 stderr에 남기고 1로 끝난다. 숫자로 비교한다(`1.10.0`은 `1.9.0`보다 크다). 뽑은 버전이 없으면 0이다.
   - `deploy-version.sh check "<제목>" "<PR 브랜치>"`: 아래를 차례로 보고, 어긋나면 이유를 stderr에 남기고 1로 끝난다. 모두 맞으면 0으로 끝난다.
     1. 제목이 `parse`가 받는 형식이다.
     2. PR 브랜치가 제목의 브랜치와 같다. 예: 제목 `Merge release/1.4.0 into main`이면 브랜치는 `release/1.4.0`이어야 하고 `hotfix/1.4.0`이면 실패한다.
     3. 버전이 표준 입력에서 뽑은 버전에 없다(아직 쓰이지 않았다).
     4. `above`를 통과한다.
   - 인자가 맞지 않으면 사용법을 stderr에 남기고 2로 끝난다.
   - 제목과 브랜치 이름은 인자로만 받고, `eval`이나 따옴표 없는 확장으로 셸에 다시 넣지 않는다.
2. `.github/workflows/deploy-version-check.yml`을 만든다.
   - 워크플로 이름 `배포 버전 검사`, `on: pull_request`의 `branches: [ main ]`, `types: [ opened, edited, synchronize, reopened ]`
   - 최상위 `permissions: contents: read`
   - job 하나, job `name: 배포 버전 검사`(ruleset 필수 검사에 걸 이름이다), `runs-on: ubuntu-latest`, `timeout-minutes: 5`(GitHub API가 응답 없이 멈춰도 기본 6시간을 기다리지 않게)
   - 단계: checkout → `gh api`로 저장소의 태그 이름을 모두 읽어(`--paginate`) `bash .github/scripts/deploy-version.sh check "$PR_TITLE" "$PR_BRANCH"`의 표준 입력으로 넘긴다.
   - 태그 목록을 읽지 못하면 단계가 실패해야 한다. 파이프로 넘길 때 `gh`가 실패해도 빈 입력으로 검사가 통과하지 않게, 단계에 `shell: bash`(GitHub Actions가 `-eo pipefail`로 돌린다)를 주거나 목록을 먼저 변수에 받아 실패를 확인한 뒤 넘긴다.
   - PR 제목(`github.event.pull_request.title`)과 브랜치(`github.head_ref`)는 단계의 `env`로 `PR_TITLE`·`PR_BRANCH`에 넘긴다. `gh`에는 `GH_TOKEN: ${{ github.token }}`을 준다.
   - 테스트나 빌드를 돌리지 않는다.
   - 주석은 이 워크플로가 왜 있는지 한두 줄만 쓴다.

## 주의사항

- 하지 마라: `run:` 안에 `${{ github.event.pull_request.title }}`나 `${{ github.head_ref }}`를 바로 쓰기. 이유: 제목에 `"; curl …` 같은 글자가 섞이면 러너에서 명령으로 실행된다.
- 하지 마라: 태그를 `git tag`로 읽으려고 checkout에 `fetch-depth: 0`이나 `fetch-tags`를 주기. 이유: PR에서 돈 checkout은 PR 머지 결과라 태그가 다 오지 않을 수 있고, `gh api`가 원격의 태그를 그대로 준다.
- 하지 마라: `ci.yml`·`cd.yml`을 고치기. 이유: 다음 step의 범위다.
- 하지 마라: 스크립트·워크플로 주석에 시나리오·요구사항 ID를 쓰기. 이유: spec은 작업 뒤 보관되고 코드만 남는다.

## Acceptance Criteria

```bash
# 워크플로 정적 검사. 기존 cd.yml 배포 단계의 셸 따옴표 안내는 범위 밖이라 셸 검사는 따로 한다
docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.7 -shellcheck= -color=false
docker run --rm -v "$PWD:/mnt" -w /mnt koalaman/shellcheck:v0.10.0 .github/scripts/deploy-version.sh
test -x .github/scripts/deploy-version.sh
test "$(git ls-files -s .github/scripts/deploy-version.sh | cut -c1-6)" = 100755
# parse: 버전을 꺼낸다. PR 번호가 붙은 제목도 받는다
test "$(bash .github/scripts/deploy-version.sh parse 'Merge release/1.4.0 into main')" = 1.4.0
test "$(bash .github/scripts/deploy-version.sh parse 'Merge hotfix/1.4.1 into main (#512)')" = 1.4.1
test "$(bash .github/scripts/deploy-version.sh parse 'Merge release/1.10.0 into main')" = 1.10.0
# parse: 형식이 틀리면 실패한다
# expect: 1
bash .github/scripts/deploy-version.sh parse 'release 1.4.0'
# expect: 1
bash .github/scripts/deploy-version.sh parse 'Merge release/1.4 into main'
# expect: 1
bash .github/scripts/deploy-version.sh parse 'Merge release/1.4.0 into develop'
# expect: 1
bash .github/scripts/deploy-version.sh parse 'Merge feature/1.4.0 into main'
# expect: 1
bash .github/scripts/deploy-version.sh parse 'x Merge release/1.4.0 into main'
# check: 올바른 PR은 통과한다
printf 'v1.2.0\nv1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.4.0 into main' release/1.4.0
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge hotfix/1.3.1 into main' hotfix/1.3.1
printf 'v1.9.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.10.0 into main' release/1.10.0
printf 'v1.3.0\nprod-20261215\nv9.0.0-rc1\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.4.0 into main' release/1.4.0
printf '' | bash .github/scripts/deploy-version.sh check 'Merge release/1.0.0 into main' release/1.0.0
# above: 가장 큰 쓰인 버전보다 커야 한다
printf 'v1.4.0\nv1.5.0\n' | bash .github/scripts/deploy-version.sh above 1.5.1
printf '' | bash .github/scripts/deploy-version.sh above 1.0.0
# expect: 1
printf 'v1.4.0\nv1.5.0\n' | bash .github/scripts/deploy-version.sh above 1.4.1
# expect: 1
printf 'v1.5.0\n' | bash .github/scripts/deploy-version.sh above 1.5.0
# above: 태그가 없어도 앞선 머지 기록의 더 높은 버전보다 작으면 실패한다
# expect: 1
printf 'v1.4.0\nMerge release/1.5.0 into main (#50)\n' | bash .github/scripts/deploy-version.sh above 1.4.1
# check: 형식이 틀린 제목은 실패한다
# expect: 1
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'release 1.4.0' release/1.4.0
# check: 브랜치와 다른 버전·종류는 실패한다
# expect: 1
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.5.0 into main' release/1.4.0
# expect: 1
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.4.0 into main' hotfix/1.4.0
# check: 이미 있는 태그는 실패한다
# expect: 1
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.3.0 into main' release/1.3.0
# check: 가장 큰 태그보다 작으면 실패한다
# expect: 1
printf 'v1.3.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.2.9 into main' release/1.2.9
# expect: 1
printf 'v1.10.0\n' | bash .github/scripts/deploy-version.sh check 'Merge release/1.9.0 into main' release/1.9.0
# 인자가 모자라면 2로 끝난다
# expect: 2
bash .github/scripts/deploy-version.sh check 'Merge release/1.4.0 into main'
# 제목에 섞인 셸 명령이 실행되지 않는다
# expect: 1
bash .github/scripts/deploy-version.sh parse 'Merge release/1.4.0 into main$(touch deploy-version-pwned)'
# expect: 1
test -e deploy-version-pwned
# 워크플로가 main PR의 네 이벤트에서 돌고 읽기 권한만 갖는다
grep -qE '^name: 배포 버전 검사$' .github/workflows/deploy-version-check.yml
grep -qE '^    name: 배포 버전 검사$' .github/workflows/deploy-version-check.yml
grep -qE "branches: \[ ?'?main'? ?\]" .github/workflows/deploy-version-check.yml
grep -qE 'types: \[ ?opened, ?edited, ?synchronize, ?reopened ?\]' .github/workflows/deploy-version-check.yml
test "$(awk '/^permissions:/{f=1;next} f&&/^[^ ]/{f=0} f&&NF' .github/workflows/deploy-version-check.yml)" = "  contents: read"
# expect: 1
grep -qE 'contents: write' .github/workflows/deploy-version-check.yml
# 스크립트를 부르고 테스트·빌드는 돌리지 않는다
grep -qF 'deploy-version.sh check' .github/workflows/deploy-version-check.yml
grep -qE '^    timeout-minutes: 5$' .github/workflows/deploy-version-check.yml
# expect: 1
grep -qE 'gradlew|ci\.yml' .github/workflows/deploy-version-check.yml
# PR 제목과 브랜치는 env로만 넘긴다
test "$(grep -cE 'github\.(event\.pull_request\.title|head_ref)' .github/workflows/deploy-version-check.yml)" -ge 2
# expect: 1
grep -E 'github\.(event\.pull_request\.title|head_ref)' .github/workflows/deploy-version-check.yml | grep -qvE '^[[:space:]]+[A-Z_]+: \$\{\{ github\.(event\.pull_request\.title|head_ref) \}\}$'
# 태그 목록을 읽지 못하면 빈 입력으로 통과하지 않는다
grep -qE '^[[:space:]]+shell: bash$|pipefail|tags=\$\(gh api' .github/workflows/deploy-version-check.yml
# 다른 워크플로는 이 step에서 바꾸지 않는다
test -z "$(git diff origin/develop -- .github/workflows/ci.yml .github/workflows/cd.yml)"
```
