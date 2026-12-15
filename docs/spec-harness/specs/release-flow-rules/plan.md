# Plan: release-flow-rules

- 상태: Approved

---

## Summary

- 운영 배포 절차(버전, release·hotfix, 태그)를 새 `docs/conventions/deploy.md` 한 곳에 모으고, 보호 문장을 ruleset 기준으로 고친다.
- main으로 가는 PR의 제목과 버전을 머지 전에 검사하고, CD가 배포에 성공하면 머지 커밋 제목에서 버전을 읽어 태그와 GitHub Release를 만든다.
- 쓰기 권한은 태그 job에만 준다. release·hotfix 브랜치의 develop PR은 pre-PR 리뷰 hook을 통과한다.

## 기술 맥락

- **스택**: GitHub Actions 워크플로, 셸 스크립트 하나, Claude Code hook(Python), 규칙 문서
- **새 의존성**: 없음. 태그·Release는 러너에 있는 `gh` CLI로 만든다.
- **성능·제약**: 배포 버전 검사는 테스트를 돌리지 않아 몇 초 안에 끝난다. 태그 job은 배포 뒤에 돌아 배포 시간에 영향이 없다.
- **규모·범위**: `.github/workflows/ci.yml`, `.github/workflows/cd.yml`, `.github/workflows/deploy-version-check.yml`(새), `.github/scripts/deploy-version.sh`(새), `.claude/hooks/require-pre-pr-review.py`, `CLAUDE.md`, `docs/conventions/branch.md`, `docs/conventions/deploy.md`(새), `docs/conventions/pull-request.md`, `docs/conventions/review.md`
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·인증·데이터 모델·상태 전이 코드를 바꾸지 않는다. 운영 배포의 조건(CI 성공, main 최신 확인, concurrency)은 그대로 두고 그 뒤에 태그 job만 더한다.
- **참조 규약 위반 여부**
  - git flow 결정(`20261118-pr357-git-flow-release`)의 `hotfix/<name>`을 `hotfix/<버전>`으로 바꾸고, 그 결정이 미뤄 둔 첫 배포 버전을 `1.0.0`으로 정한다. Root Sync에서 그 ADR을 새 ADR로 대체한다. 대체하는 ADR에는 그 ADR에서 그대로 남는 결정(git flow, 작업 브랜치 squash, release·hotfix merge commit, hotfix의 develop 반영)을 옮겨 적는다. 워크플로 권한을 읽기로 줄이는 것은 설정 정리라 ADR로 남기지 않는다.
  - 운영 배포 결정(`20261215-pr466-ci-before-prod-deploy`)의 배포 조건과 "CI를 부르는 job에는 비밀 값을 넘기지 않는다"를 지킨다. 태그 job은 배포 job 뒤에 붙으므로 그 결정을 바꾸지 않는다.
  - 위험 명령 결정(`20261118-pr348-replace-policy-hook-with-deny`)은 정책 hook을 없앤 것이고, pre-PR 리뷰 hook은 그 뒤에 생긴 별개의 hook이라 부딪히지 않는다.
- **트랜잭션 경계**: 해당 없음
- **시나리오 충족**: 워크플로·hook·문서를 읽는 명령, actionlint, 버전 스크립트를 예시 값으로 돌리는 명령, hook에 예시 명령을 넣는 명령으로 머지 전에 확인한다. 실제 태그·Release와 PR 화면의 검사는 첫 release에서 확인한다.

## 구조 결정

### 버전 스크립트 `.github/scripts/deploy-version.sh`

두 워크플로가 같은 판정을 쓰고, 머지 전에 로컬에서 예시 값으로 돌려 볼 수 있게 판정을 스크립트 하나에 둔다.

- `deploy-version.sh parse "<제목>"`: 제목이 `^Merge (release|hotfix)/([0-9]+\.[0-9]+\.[0-9]+) into main( \(#[0-9]+\))?$`이면 버전을 출력하고, 아니면 이유를 stderr에 남기고 1로 끝난다. 끝의 ` (#N)`는 GitHub가 머지 커밋 제목에 PR 번호를 붙인 경우다.
- 표준 입력은 "쓰인 버전" 목록이다. 한 줄에 하나씩 태그 이름이나 머지 커밋 제목을 받고, `vX.Y.Z` 형식 태그와 `parse`가 받는 형식의 제목에서만 버전을 뽑는다. 그 밖의 줄은 무시한다.
- `deploy-version.sh above "<버전>"`: 버전이 표준 입력에서 뽑은 버전 중 가장 큰 것보다 크면 0, 아니면 이유를 남기고 1로 끝난다. 뽑은 버전이 없으면 0이다. 숫자로 비교한다.
- `deploy-version.sh check "<제목>" "<PR 브랜치>"`: 제목 형식, 제목의 버전과 브랜치 이름(`release/<버전>`·`hotfix/<버전>`)의 일치, 버전이 아직 쓰이지 않음, `above`를 차례로 보고 어긋나면 이유를 남기고 1로 끝난다.
- 제목과 브랜치 이름은 인자로만 받는다. 워크플로는 이 값을 환경 변수로 넘기고 `"$VAR"`로 인자에 넣는다.

### 배포 버전 검사 `.github/workflows/deploy-version-check.yml`

- `on: pull_request: branches: [ main ], types: [ opened, edited, synchronize, reopened ]`. 제목만 고쳐도 다시 돈다.
- 최상위 `permissions: contents: read`. job 이름은 "배포 버전 검사", `timeout-minutes: 5`.
- checkout 뒤 `gh api`로 태그 이름 목록을 읽어 `deploy-version.sh check`에 넘긴다. 읽지 못하면 실패한다.

### CD 태그 job (`cd.yml`)

- 최상위에 `permissions: contents: read`를 둔다. 배포 job의 `gh api` 읽기는 이 권한으로 된다.
- job `tag`(이름 "버전 태그"): `needs: deploy`, `if: needs.deploy.result == 'success'`, job 권한 `contents: write`, `timeout-minutes: 5`.
- checkout(그 실행의 커밋) 뒤 `git log -1 --format=%s`로 머지 커밋 제목을 읽는다. 이벤트 값을 셸에 넣지 않는다.
- `deploy-version.sh parse`로 버전을 꺼낸다. 실패하면 job이 실패한다.
- `v<버전>` 태그가 있으면 가리키는 커밋을 실행의 커밋과 비교한다.
  - 같으면 Release가 있는지 보고, 없으면 Release만 만들고 있으면 아무것도 하지 않고 끝낸다.
  - 다르면 이유를 남기고 실패한다. 태그를 지우거나 옮기지 않는다.
- 없으면 태그 이름 목록과 그 커밋 앞의 main 머지 커밋 제목(`git log --first-parent --format=%s HEAD^`)을 함께 `deploy-version.sh above <버전>`에 넘긴다. checkout은 이 기록을 읽으려고 `fetch-depth: 0`으로 한다. 실패하면 태그를 만들지 않고 실패한다.
- 통과하면 `gh release create v<버전> --target <실행의 커밋> --title v<버전> --generate-notes`로 태그와 Release를 함께 만든다. 노트는 직전 Release부터 GitHub가 만든 PR 목록이다.
- 배포 job, `ci` job, concurrency 그룹은 바꾸지 않는다.

### `ci.yml`

- 최상위에 `permissions: contents: read`만 더한다. CD가 부를 때도 호출한 쪽 권한보다 넓어지지 않는다.

### pre-PR 리뷰 hook

- `gh pr create`의 head를 `--head`·`-H` 값(`owner:` 앞부분은 뗀다)으로, 없으면 명령이 도는 폴더의 현재 브랜치(`git branch --show-current`)로 정한다.
- base가 develop이고 head가 `release/`·`hotfix/`로 시작하면 검사하지 않고 통과시킨다. 그 밖은 지금 검사를 그대로 한다.

### 문서

- `docs/conventions/deploy.md`(새): 버전 정하기, release 절차(수정 PR, 충돌), hotfix 절차, 머지 뒤 CD와 태그, CD 다시 실행, 머지 뒤 실패. PR의 제목과 머지 방식은 `pull-request.md`를 가리킨다. `##` 사이 `---`.
- `docs/conventions/branch.md`: 브랜치 종류 표(`hotfix/<버전>`, release 수정 브랜치 행, 머지 방식 없음), ruleset 보호 표, 작업 브랜치 이름, worktree(develop이 아닌 시작점 한 줄)만 남긴다. "배포 (release)"·"긴급 수정 (hotfix)" 절은 지우고 `deploy.md`를 가리킨다.
- `CLAUDE.md`: "보호 장치"의 branch protection 문장을 ruleset 기준으로 고치고, "작업별로 따를 문서" 표에 운영 배포(release·hotfix) → `docs/conventions/deploy.md` 줄을 더하고, spec-harness 절에 release·hotfix 작업은 `run` skill로 하지 않는다는 줄을 더한다.
- `docs/conventions/pull-request.md`: 모든 PR의 종류별 base·제목·머지 방식을 한 표로 정하고 `--delete-branch` 예외 문장을 지운다.
- `docs/conventions/review.md`: pre-PR 리뷰 대상에서 release·hotfix 브랜치의 develop PR을 빼고, hook이 통과시킨다고 적는다.

## 설계 문서 구성

- [x] `adr.md` — PR#357을 대체하는 ADR 하나(남는 git flow 결정 + 버전 규칙, 태그 자동화, 머지 전 검사)
- 그 밖의 하위 설계 문서 없음. 애플리케이션 구조·데이터·API를 바꾸지 않는다.

## Phase 구성

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 워크플로·스크립트, hook, 문서를 고친다. 이 phase 끝에 "배포 성공 뒤에만 태그 job이 돌고 쓰기 권한은 그 job에만 있으며, 버전 판정과 hook이 예시 값에서 맞게 통과·실패하고, 배포 절차가 `deploy.md` 한 곳에 있다"가 검증된다.

## 복잡도·예외 기록

해당 없음
