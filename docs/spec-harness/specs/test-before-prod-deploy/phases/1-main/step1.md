# Step 1 — deploy-after-ci

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

main push에서 CD 워크플로가 CI를 불러 두 테스트를 모두 돌리고, CI가 성공했을 때만, 한 번에 하나씩, main 최신 커밋일 때만 운영에 배포하게 한다. 규칙 문서를 그 동작에 맞춘다.

## 관련 문서

- `docs/spec-harness/specs/test-before-prod-deploy/spec.md` — 요구사항, Edge Cases
- `docs/spec-harness/specs/test-before-prod-deploy/scenarios.md` — 확인할 시나리오와 값
- `docs/spec-harness/specs/test-before-prod-deploy/plan.md` — 구조 결정
- `.github/workflows/ci.yml`, `.github/workflows/cd.yml` — 바꿀 파일
- `docs/conventions/branch.md` — 브랜치 표의 `main` 행, "배포 (release)"·"긴급 수정 (hotfix)" 절

## 검증 대상

- SCN-001 main push에서 CI가 먼저 돌고 성공하면 배포한다 (FR-001, FR-002, SC-001, SC-003)
- SCN-002 CI가 실패하면 배포하지 않는다 (FR-002, SC-001)
- SCN-003 CI가 취소되면 배포하지 않는다 (FR-002, SC-001)
- SCN-004 CI가 테스트한 커밋을 배포한다 (FR-003, SC-001)
- SCN-005 PR·develop CI는 그대로다 (FR-004, SC-002)
- SCN-006 배포 job의 기존 단계와 비밀 값이 그대로다 (FR-005, SC-001)
- SCN-007 문서만 바뀐 main push도 두 테스트를 돌린다 (FR-001, SC-003)
- SCN-008 호출된 CI의 변경 경로 판정이 main push의 앞뒤 커밋을 비교한다 (FR-001)
- SCN-009 CI 호출 job은 비밀 값을 넘겨받지 않는다 (FR-006, SC-001)
- SCN-010 main 최신이 아닌 커밋은 배포하지 않는다 (FR-007, SC-001)
- SCN-011 규칙 문서가 CI 통과 뒤 배포와 배포 뒤 태그를 말한다 (FR-008)
- SCN-012 겹친 실행에서 main 최신 커밋이 배포된다 (FR-007, SC-001)

머지 전에는 아래 AC가 워크플로 파일과 문서를 읽어 확인한다. SCN-001의 실행 순서, SCN-007의 테스트 실행, SCN-008의 판정 범위 로그, SCN-010·SCN-012의 겹침은 머지 뒤 main push의 Actions 실행 화면에서 확인한다.

## 구현 지시

이 저장소에는 워크플로를 실행해 보는 테스트가 없다. 시나리오는 아래 AC의 파일 확인 명령으로 옮긴다. 시나리오가 적은 값(job 이름, 입력 `run-all-tests`, 그룹 `deploy-prod`, `cancel-in-progress: false`)을 그대로 쓴다.

1. `ci.yml`의 `on`에 `workflow_call`을 더하고 boolean 입력 `run-all-tests`(기본 `false`)를 둔다.
2. `ci.yml`의 두 테스트 job(`unit-slice`, `integration`) `if`에 `inputs.run-all-tests ||`를 더해, 입력이 참이면 변경 경로 판정과 상관없이 돌게 한다. 나머지 조건, `pull_request`·`push` 조건, job 이름, 변경 경로 판정 코드는 바꾸지 않는다.
3. `ci.yml` 주석 가운데 이 워크플로가 PR과 develop push에서만 돈다고 읽히는 문장을 CD가 main push에서도 부른다는 뜻이 들어가게 고친다. 주석은 필요한 만큼만 쓴다.
4. `cd.yml`의 `jobs`에 CI를 부르는 job `ci`를 배포 job 앞에 더한다(`uses: ./.github/workflows/ci.yml`, `with: run-all-tests: true`). `secrets` 키를 두지 않는다.
5. `cd.yml` 워크플로 최상위(`on` 다음)에 `concurrency`(`group: deploy-prod`, `cancel-in-progress: false`)를 건다. 배포 job(`deploy`)에는 `needs: ci`와 `if: needs.ci.result == 'success'`를 건다.
6. 배포 job의 `steps` 맨 앞에 단계 하나를 더한다. `gh api`로 저장소 main 브랜치의 최신 커밋 SHA를 읽어 `github.sha`와 다르면 이유를 출력하고 실패로 끝낸다. `gh`에는 `GH_TOKEN: ${{ github.token }}`을 준다. 기존 단계는 한 줄도 바꾸지 않는다.
7. `docs/conventions/branch.md`를 고친다.
   - 브랜치 표의 `main` 행과 "배포 (release)" 3단계의 "push되면 CD가 운영에 배포한다"는 뜻의 문장을, CI(두 테스트)를 통과해야 CD가 운영에 배포한다는 뜻으로 바꾼다.
   - "배포 (release)" 4단계와 "긴급 수정 (hotfix)" 2단계의 태그는 그 PR의 머지 커밋에, 그 커밋의 CD 실행에서 배포가 성공한 것을 확인한 뒤 붙인다고 쓴다. 최신이 아니라서 배포되지 않은 머지 커밋에는 태그를 붙이지 않는다고 쓴다.
   - 태그 명령은 `origin/main` 대신 그 PR의 머지 커밋에 붙이게 고친다. 머지 커밋은 `gh pr view <번호> --json mergeCommit --jq .mergeCommit.oid`로 얻는다.
   - 이 밖의 문장은 바꾸지 않는다.

## 주의사항

- 하지 마라: `ci.yml`의 job 이름(`변경 경로 판정`, `단위/슬라이스 테스트`, `통합 테스트`)을 바꾸기. 이유: develop·main·`release/**` ruleset의 필수 검사 이름이라 바뀌면 PR이 머지되지 않는다.
- 하지 마라: `cd.yml` 배포 job의 기존 단계(빌드 명령의 `-x test` 포함, Docker, SSH)를 고치기. 이유: 배포 단계 변경은 범위 밖이고, 테스트는 앞의 CI job이 맡는다.
- 하지 마라: `workflow_run`으로 CI 완료를 기다리게 하기. 이유: 기본 브랜치(develop)의 `cd.yml`로 돌아 배포하지 않은 변경이 운영 배포에 적용된다.
- 하지 마라: CI job에 `secrets`를 어떤 형태(`inherit`든 이름별이든)로든 주기. 이유: 테스트 코드와 테스트 의존성이 Docker Hub·SSH 비밀 값에 닿는다.
- 하지 마라: concurrency를 배포 job에만 걸기. 이유: 배포 job이 테스트가 끝난 순서로 줄을 서서, 늦게 끝난 옛 실행이 기다리던 main 최신 실행을 취소시키고 자신은 최신 확인에서 멈춰 아무것도 배포되지 않을 수 있다.
- 하지 마라: `cancel-in-progress: true`로 두기. 이유: 진행 중인 SSH 배포가 중간에 끊겨 운영 컨테이너가 내려간 채로 남을 수 있다.
- 하지 마라: `ci.yml`의 변경 경로 판정 코드를 고치기. 이유: 호출된 워크플로도 이벤트 이름이 push라 지금 코드가 push 범위를 쓴다.
- 하지 마라: `docs/conventions/branch.md`의 보호 문장과 위 지시 7 밖의 release·hotfix 절차를 고치기. 이유: 별도 작업(#465)의 범위다.
- 하지 마라: 워크플로 주석에 시나리오·요구사항 ID를 쓰기. 이유: spec은 작업 뒤 보관되고 코드만 남는다.

## Acceptance Criteria

```bash
# 워크플로 정적 검사. 배포 단계의 기존 셸 따옴표 안내는 범위 밖이라 셸 검사는 뺀다
docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.7 -shellcheck= -color=false
# ci.yml이 불릴 수 있고 run-all-tests 입력을 받는다
grep -qE '^  workflow_call:' .github/workflows/ci.yml
grep -qE '^      run-all-tests:' .github/workflows/ci.yml
# 두 테스트 job이 입력이 참이면 돌고, 지금 조건은 그대로 남았다
test "$(grep -cE '^    if: .*inputs\.run-all-tests' .github/workflows/ci.yml)" = 2
test "$(grep -cF "needs.changes.result != 'success' || needs.changes.outputs.code == 'true'" .github/workflows/ci.yml)" = 2
# ci.yml에서 지운 주석 아닌 줄은 두 테스트 job의 if뿐이고 job 이름은 그대로다
test "$(git diff origin/develop -- .github/workflows/ci.yml | grep -E '^-[^-]' | grep -vE '^-[[:space:]]*(#|$)' | grep -cvE '^-    if: ')" = 0
test "$(grep -cE '^    name: (변경 경로 판정|단위/슬라이스 테스트|통합 테스트)$' .github/workflows/ci.yml)" = 3
# 변경 경로 판정은 이벤트 이름이 push인지로 범위를 가른다
grep -qF 'if [ "${{ github.event_name }}" = "push" ]; then' .github/workflows/ci.yml
# cd.yml이 ci.yml을 모든 테스트로 부른다
grep -qE '^    uses: \./\.github/workflows/ci\.yml$' .github/workflows/cd.yml
grep -qE '^      run-all-tests: true$' .github/workflows/cd.yml
# CI 호출 job에 secrets 키가 없다
# expect: 1
awk '/^  ci:/{f=1;next} /^  [^ #]/{f=0} f' .github/workflows/cd.yml | grep -qE '^[[:space:]]+secrets:'
# 배포 job이 CI 성공을 기다린다
grep -qE '^    needs: ci$' .github/workflows/cd.yml
grep -qE "^    if: .*needs\.ci\.result == 'success'" .github/workflows/cd.yml
# CD 실행 전체가 한 그룹이다
grep -qE '^concurrency:' .github/workflows/cd.yml
grep -qE '^  group: deploy-prod$' .github/workflows/cd.yml
grep -qE '^  cancel-in-progress: false$' .github/workflows/cd.yml
# 배포 job의 첫 단계가 main 최신 커밋과 실행 커밋을 비교한다
awk '/^  deploy:/{f=1} f' .github/workflows/cd.yml | awk '/^    steps:/{s=1;next} s && /^      - /{n++} n==1' | grep -q 'github.sha'
awk '/^  deploy:/{f=1} f' .github/workflows/cd.yml | awk '/^    steps:/{s=1;next} s && /^      - /{n++} n==1' | grep -q 'gh api'
# cd.yml에서 지운 줄이 없다(기존 단계·env·secrets가 그대로)
# expect: 1
git diff origin/develop -- .github/workflows/cd.yml | grep -qE '^-[^-]'
# 두 워크플로 모두 checkout에 다른 ref를 주지 않아 실행 커밋을 쓴다
# expect: 1
grep -qE '^[[:space:]]+ref:' .github/workflows/ci.yml .github/workflows/cd.yml
# branch.md에서 머지하면 바로 배포되는 듯한 옛 문장이 사라졌다
# expect: 1
grep -qE 'cd\.yml`\)가 운영에 배포한다|main에 push되면 CD가 운영에 배포한다' docs/conventions/branch.md
# branch.md가 CI 통과 뒤 배포와 배포 성공 확인 뒤 태그를 말한다
test "$(grep -E '배포' docs/conventions/branch.md | grep -c 'CI')" -ge 2
test "$(grep -E '태그' docs/conventions/branch.md | grep -E '배포' | grep -cE '성공|확인')" -ge 2
# 태그는 origin/main이 아니라 머지 커밋에 붙이고, 배포되지 않은 커밋에는 붙이지 않는다
# expect: 1
grep -qF 'git tag v<버전> origin/main' docs/conventions/branch.md
test "$(grep -E '태그' docs/conventions/branch.md | grep -c '머지 커밋')" -ge 2
grep -E '태그' docs/conventions/branch.md | grep -E '배포되지 않' | grep -q '않는다'
```
