# Step 2 — cd-version-tag

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

CD가 운영 배포에 성공하면 머지 커밋 제목의 버전으로 `v<버전>` 태그와 GitHub Release를 그 커밋에 만든다. 워크플로 최상위 권한을 읽기로 줄이고, 쓰기 권한은 태그 job에만 준다.

## 관련 문서

- `docs/spec-harness/specs/release-flow-rules/spec.md` — FR-008, FR-009, Edge Cases, 제약사항, 가정
- `docs/spec-harness/specs/release-flow-rules/scenarios.md` — SCN-001~008, SCN-013
- `docs/spec-harness/specs/release-flow-rules/plan.md` — "CD 태그 job", "`ci.yml`"
- `.github/scripts/deploy-version.sh` — step 1에서 만든 판정 스크립트(`parse`)
- `.github/workflows/cd.yml`, `.github/workflows/ci.yml` — 바꿀 파일

## 검증 대상

- SCN-001 release 배포에 성공하면 태그와 Release가 생긴다 (FR-008, SC-003, SC-004)
- SCN-002 hotfix 배포에 성공하면 태그와 Release가 생긴다 (FR-004, FR-008, SC-003)
- SCN-003 배포 job이 성공하지 않으면 태그가 없다 (FR-008, SC-003)
- SCN-004 같은 커밋에 태그가 이미 있으면 태그를 두고 성공한다 (FR-008, SC-003)
- SCN-005 다른 커밋에 태그가 이미 있으면 기존 태그를 두고 실패한다 (FR-008, SC-003)
- SCN-006 제목에서 버전을 읽지 못하면 실패한다 (FR-008, SC-003)
- SCN-007 쓰기 권한은 태그 job에만 있다 (FR-009, SC-003)
- SCN-008 PR 제목과 커밋 제목은 환경 변수로만 셸에 들어간다 (FR-008, SC-003) — 이 step은 커밋 제목까지
- SCN-013 배포 조건과 필수 검사 이름이 그대로다 (FR-008, FR-009, SC-003)
- SCN-023 GitHub API를 읽지 못하면 태그가 없다고 보지 않는다 (FR-008, SC-003) — 이 step은 태그 job까지
- SCN-024 태그 job은 앞서 쓰인 가장 큰 버전보다 크지 않은 버전에 태그를 만들지 않는다 (FR-008, SC-003) — 이 step은 태그 job이 `above`를 부르는 것까지

실제 태그와 Release는 머지 뒤 첫 release(`1.0.0`) 배포에서 확인한다. 머지 전에는 아래 AC가 워크플로 파일을 읽어 확인한다.

## 구현 지시

1. `cd.yml`의 `on` 블록 다음에 최상위 `permissions: contents: read`를 더한다. 배포 job의 `gh api` 읽기는 이 권한으로 된다.
2. `cd.yml`의 `jobs` 맨 끝에 job `tag`를 더한다.
   - `name: 버전 태그`, `needs: deploy`, `if: needs.deploy.result == 'success'`, `runs-on: ubuntu-latest`, `timeout-minutes: 5`(GitHub API가 응답 없이 멈춰도 기본 6시간을 기다리지 않게)
   - job 권한 `permissions: contents: write`
   - 단계 1: `actions/checkout@v4`, `fetch-depth: 0`(ref를 주지 않아 그 실행의 커밋을 쓴다. 앞선 main 머지 기록을 읽으려고 전체 기록을 받는다)
   - 단계 2: `git log -1 --format=%s`로 그 커밋의 제목을 읽고 `bash .github/scripts/deploy-version.sh parse`로 버전을 꺼낸다. 꺼내지 못하면 스크립트가 남긴 이유와 함께 job이 실패한다.
   - 이어서 `v<버전>` 태그가 원격에 있는지 본다. 태그가 가리키는 커밋은 `gh api "repos/$GITHUB_REPOSITORY/commits/v<버전>" --jq .sha`처럼 커밋 SHA로 풀어서 비교한다.
     - "없다"는 GitHub API가 404로 답했을 때만이다. 그 밖의 오류(네트워크, 권한)면 실패로 끝낸다. 이미 있는 태그 이름으로 `gh release create`를 부르면 `--target`을 무시하고 기존 태그에 Release를 붙이기 때문이다.
     - 없으면 태그 이름 목록(`gh api`, `--paginate`, 읽지 못하면 실패)과 그 커밋 앞의 main 머지 커밋 제목(`git log --first-parent --format=%s HEAD^`)을 함께 `bash .github/scripts/deploy-version.sh above <버전>`의 표준 입력으로 넘긴다. 실패하면 태그를 만들지 않고 실패로 끝낸다. release가 머지되어 배포되기 전에 머지된 hotfix가 더 높은 release 코드까지 담아 배포될 때 낮은 번호가 붙지 않게 하려는 것이다. main 최신이 아니라 실행 커밋의 조상만 보는 것은, 배포 뒤 들어온 머지 때문에 정상 배포가 태그를 못 받지 않게 하려는 것이다.
     - 통과하면 `gh release create "v<버전>" --target "$GITHUB_SHA" --title "v<버전>" --generate-notes`로 태그와 Release를 함께 만든다.
     - 있고 그 커밋이 `$GITHUB_SHA`와 같으면 태그는 건드리지 않는다. Release가 없을 때만(`gh release view`가 실패할 때) Release를 만들고, 있으면 그대로 성공으로 끝낸다.
     - 있고 커밋이 다르면 두 커밋 SHA를 적은 이유를 출력하고 실패로 끝낸다.
   - `gh`에는 `GH_TOKEN: ${{ github.token }}`을 준다.
   - 주석은 이 job이 왜 배포 뒤에 도는지와 실패해도 운영은 그대로라는 것만 한두 줄로 쓴다.
3. `ci.yml`의 `on` 블록 다음에 최상위 `permissions: contents: read`를 더한다.
4. `ci.yml`의 "두 테스트 잡의 name은 브랜치 보호의 필수 체크 이름이다. 바꾸면 브랜치 보호 설정의 필수 체크도 함께 바꿔야 한다." 주석에서 "브랜치 보호"를 "ruleset"으로 고친다. 그 밖의 줄은 바꾸지 않는다.

## 주의사항

- 하지 마라: 배포 job(`deploy`)·`ci` job·concurrency 블록의 줄을 고치거나 지우기. 이유: 배포 조건과 단계는 이 작업 범위 밖이고 운영 배포가 달라진다.
- 하지 마라: 태그 job에서 `github.event.head_commit.message`나 `github.event.commits`를 읽기. 이유: 커밋 제목은 사람이 쓴 값이라 `${{ }}`로 셸에 들어가면 섞인 명령이 실행된다. checkout한 커밋에서 `git log`로 읽는다.
- 하지 마라: 이미 있는 태그를 지우거나 옮기기(`git tag -d`, `--delete`, `--force`, `gh release delete`). 이유: 이미 배포된 버전의 기록이 바뀐다.
- 하지 마라: 태그 job이 실패할 때 운영을 되돌리거나 배포 job을 다시 돌리게 하기. 이유: 배포된 코드는 테스트를 통과했고, 태그 하나 때문에 운영을 내리면 손해가 더 크다.
- 하지 마라: `contents: write`를 최상위나 다른 job에 주기. 이유: 테스트 코드와 배포 단계가 저장소에 쓸 수 있게 된다.
- 하지 마라: `ci.yml` job 이름을 바꾸기. 이유: ruleset의 필수 검사 이름이라 바뀌면 PR이 머지되지 않는다.
- 하지 마라: 워크플로 주석에 시나리오·요구사항 ID를 쓰기. 이유: spec은 작업 뒤 보관되고 코드만 남는다.

## Acceptance Criteria

```bash
# 워크플로 정적 검사. 기존 배포 단계의 셸 따옴표 안내는 범위 밖이라 셸 검사는 뺀다
docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.7 -shellcheck= -color=false
# 최상위 권한은 읽기 하나뿐이다
test "$(awk '/^permissions:/{f=1;next} f&&/^[^ ]/{f=0} f&&NF' .github/workflows/cd.yml)" = "  contents: read"
test "$(awk '/^permissions:/{f=1;next} f&&/^[^ ]/{f=0} f&&NF' .github/workflows/ci.yml)" = "  contents: read"
# 쓰기 권한은 워크플로 전체에서 태그 job 한 곳뿐이다
test "$(grep -rhE 'contents: write' .github/workflows | wc -l | tr -d ' ')" = 1
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^      contents: write$'
# 태그 job은 배포 job이 성공했을 때만 돈다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^    name: 버전 태그$'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^    needs: deploy$'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^    timeout-minutes: 5$'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE "^    if: needs\.deploy\.result == 'success'$"
# 머지 커밋 제목을 checkout한 커밋에서 읽어 판정 스크립트로 버전을 꺼낸다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qF 'git log -1 --format=%s'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qF 'deploy-version.sh parse'
# expect: 1
grep -qE 'head_commit|event\.commits' .github/workflows/cd.yml
# 태그와 Release를 그 실행의 커밋에 함께 만들고 노트는 자동으로 만든다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -F 'gh release create' | grep -qF -- '--generate-notes'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -F 'gh release create' | grep -qE -- '--target "?\$(GITHUB_SHA|\{\{ github\.sha \}\})'
# 새 태그를 만들기 전에 태그와 앞선 main 머지 기록의 가장 큰 버전보다 큰지 본다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qF 'deploy-version.sh above'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qF -- '--first-parent'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE 'HEAD\^|HEAD~1'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE 'fetch-depth: 0'
# 이미 있는 태그의 커밋을 실행의 커밋과 비교하고 Release 유무를 본다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE 'commits/'
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qF 'gh release view'
# 태그 조회가 404일 때만 태그가 없다고 본다
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '404|Not Found'
# 태그를 지우거나 옮기거나 운영을 되돌리지 않는다
# expect: 1
awk '/^  tag:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE 'git tag -d|--delete|--force|gh release delete|git push|ssh |docker '
# checkout에 다른 ref를 주지 않는다
# expect: 1
grep -qE '^[[:space:]]+ref:' .github/workflows/cd.yml .github/workflows/ci.yml
# 배포 job·ci job·concurrency는 그대로다(cd.yml에서 지운 줄이 없다)
# expect: 1
git diff origin/develop -- .github/workflows/cd.yml | grep -qE '^-[^-]'
grep -qE '^  group: deploy-prod$' .github/workflows/cd.yml
awk '/^  deploy:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE "^    if: needs\.ci\.result == 'success'$"
# expect: 1
awk '/^  ci:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^[[:space:]]+(secrets|permissions):'
# ci.yml에서 바뀐 것은 주석과 권한뿐이고 job 이름은 그대로다
test "$(git diff origin/develop -- .github/workflows/ci.yml | grep -E '^-[^-]' | grep -cvE '^-[[:space:]]*#')" = 0
test "$(grep -cE '^    name: (변경 경로 판정|단위/슬라이스 테스트|통합 테스트)$' .github/workflows/ci.yml)" = 3
# expect: 1
grep -qF '브랜치 보호' .github/workflows/ci.yml
```
