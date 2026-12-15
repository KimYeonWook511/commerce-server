# 내부 spec: release-flow-rules

> 이 저장소 안의 작업 하나를 정하는 내부 spec이다(제품 PRD가 아니다).
> 이 spec이 *무엇을·왜* 하는지를 확정하는 정본이고, 작업 종료 후 동결한다.
>
> 작업이 끝나면 Root Sync 단계가 이 문서를 `_archive`로 옮겨 같은 PR에 커밋한다.

- 상태: Draft
- 입력(이 spec의 출처): "GitHub issue #465 — 브랜치 규칙 문서를 지금의 ruleset과 release·hotfix 절차에 맞춘다. 이슈 #464 작업 중 대화에서 SemVer, 첫 버전 1.0.0, `hotfix/<버전>`, CD의 자동 태그·GitHub Release, 워크플로 권한 정리를 더했다."
- 변경 포인터: 없음

---

## 배경 (왜) *(필수)*

- 브랜치 보호를 옛 Branches 규칙에서 ruleset으로 옮겼다. develop·main·`release/**`·`hotfix/**`에 ruleset이 하나씩 있다.
  - main은 merge commit만, develop과 `release/**`는 squash와 merge commit을 허용한다.
  - `release/**`·`hotfix/**`는 브랜치 삭제를 막는다. 저장소의 "머지 뒤 브랜치 자동 삭제"가 main PR을 머지하자마자 브랜치를 지우면 같은 브랜치로 develop PR을 올릴 수 없기 때문이다.
  - `release/**`는 PR이 있어야 바뀌고, PR 브랜치가 release의 최신을 담아야 머지된다.
- merge commit의 제목을 GitHub 기본 문구에서 PR 제목으로 바꿨다.
- 그런데 규칙 문서는 아직 옛 상태를 말한다.
  - `CLAUDE.md`와 `docs/conventions/branch.md`가 "GitHub branch protection이 보호한다"고 적는다.
  - release·hotfix PR의 제목 규칙이 없다. 이제 PR 제목이 그대로 main·develop의 합침 커밋 제목이 된다.
  - `docs/conventions/pull-request.md`의 "hotfix 브랜치는 `--delete-branch`를 붙이지 않는다"는 삭제가 막힌 지금 필요 없다.
  - `branch.md`는 "release 브랜치에서 고친다"고만 적고, release → main 충돌을 어디서 푸는지 없다. main 쪽에서만 풀면 다음 release에서 같은 곳이 다시 부딪힌다.
  - `docs/conventions/review.md`는 develop 대상 PR을 모두 pre-PR 리뷰 대상으로 적고, `.claude/hooks/require-pre-pr-review.py`는 base가 develop이면 리뷰 기록 없이 `gh pr create`를 막는다. 그래서 main PR에서 이미 다룬 release·hotfix 변경을 develop에 되돌리는 PR도 막힌다.
- 버전은 `MAJOR.MINOR.PATCH` 형식이라고만 적혀 있고, 어느 자리를 언제 올리는지와 첫 버전이 정해지지 않았다. hotfix 브랜치 이름은 `hotfix/<name>`이라 붙일 태그 번호를 그때마다 계산해야 한다.
- 태그는 사람이 CD 실행 화면에서 SHA를 옮겨 적어 붙인다. 잊거나 잘못 적을 수 있다.
- 워크플로에 `permissions:`가 없어 테스트와 빌드가 저장소 기본 토큰 권한으로 돈다.

## 사용자 시나리오 & 테스트 *(필수)*

### 시나리오 1 — 규칙 문서만 보고 release를 해낸다 (우선순위: P1)

사람이나 agent가 `deploy.md`와 `pull-request.md`만 보고 버전을 정하고, release 브랜치·PR·머지까지 한다.

**인수 시나리오(Given/When/Then)**:

1. **Given** 마지막 태그가 `v1.2.0`이고 그 뒤 develop에 새 엔드포인트가 들어왔다, **When** agent가 release를 준비한다, **Then** 규칙대로 `1.3.0`을 제안하고 사용자가 확인한 뒤 `release/1.3.0`을 딴다.
2. **Given** `release/1.3.0`이 있다, **When** main으로 PR을 올린다, **Then** 제목이 `Merge release/1.3.0 into main`이고 merge commit으로 머지된다.
3. **Given** release에서 고친 것이 있다, **When** develop으로 PR을 올린다, **Then** 제목이 `Merge release/1.3.0 into develop`이고 pre-PR 리뷰 없이 만들어진다.

### 시나리오 2 — 배포에 성공하면 태그와 Release가 자동으로 생긴다 (우선순위: P1)

**인수 시나리오(Given/When/Then)**:

1. **Given** `Merge release/1.3.0 into main` 머지 커밋이 main에 push됐다, **When** CD가 테스트를 통과하고 배포에 성공한다, **Then** 그 커밋에 `v1.3.0` 태그와 GitHub Release가 생긴다.
2. **Given** 머지 커밋이 테스트에 실패하거나 main 최신이 아니라서 배포되지 않았다, **When** CD 실행이 끝난다, **Then** 태그와 Release는 생기지 않는다.

### 시나리오 3 — hotfix를 버전 이름으로 처리한다 (우선순위: P1)

**인수 시나리오(Given/When/Then)**:

1. **Given** 운영이 `v1.3.0`이다, **When** 긴급 수정을 시작한다, **Then** main에서 `hotfix/1.3.1`을 따고, main PR을 머지해 배포에 성공하면 `v1.3.1`이 붙고, 같은 브랜치로 develop PR을 올린다.

### 시나리오 4 — 작업 브랜치의 develop PR은 지금처럼 리뷰를 거친다 (우선순위: P1)

**인수 시나리오(Given/When/Then)**:

1. **Given** `feature/x` 브랜치에 pre-PR 리뷰 기록이 없다, **When** Claude Code가 base develop으로 `gh pr create`를 실행한다, **Then** hook이 막는다.

### Edge Cases

- 배포에 성공했는데 머지 커밋 제목에서 버전을 읽지 못하면 태그 job이 이유를 로그에 남기고 실패한다. 배포 job은 성공으로 남고 운영은 그대로다. 태그 없이 두고 그 번호는 건너뛴다.
- 만들 태그가 이미 그 커밋에 있으면(같은 배포를 다시 실행) 태그 job은 아무것도 하지 않고 성공한다. 다른 커밋에 있으면(버전을 다시 씀) 기존 태그를 건드리지 않고 실패한다. 운영은 그대로이고, 태그 없이 두고 그 번호는 건너뛴다. 버전 실수 때문에 운영을 되돌리지 않는다.
- 태그 job이 GitHub 응답 오류처럼 잠깐 생긴 문제로 실패하면 그 CD 실행을 "Re-run failed jobs"로 다시 돌린다. 배포 job은 성공했으므로 태그 job만 다시 돈다.
- release → main PR에서 충돌이 나면 release 쪽에서 푼다. release에서 딴 작업 브랜치에 main을 합쳐 충돌을 풀고, `Merge main into release/<버전>` PR로 release에 merge commit으로 머지한다. squash로 합치면 git이 main의 커밋을 합친 것으로 알아보지 못해 같은 충돌이 다시 난다.
- 머지 뒤 CD 테스트가 실패해 main이 운영보다 앞선 채 배포되지 않으면, 우연한 실패는 CD를 다시 돌리고, 코드가 깨졌으면 agent가 사용자에게 어떻게 할지 묻는다.
- `release/**`·`hotfix/**`는 ruleset이 삭제를 막아 원격에 계속 남는다. 이 작업에서는 그대로 두고, 지우는 것은 나중에 사용자가 정한다.

## 범위 *(필수)*

- **포함**
  - `CLAUDE.md`·`branch.md`의 보호 문장을 ruleset 기준으로 고친다.
  - `docs/conventions/deploy.md`(새 문서): 버전(SemVer와 올리는 기준, 첫 버전 `1.0.0`, agent가 제안하고 사용자가 확인), release·hotfix 절차, release → main 충돌을 푸는 순서, CD가 붙이는 태그, CD 다시 실행 버튼을 적는다. PR의 제목과 머지 방식은 적지 않고 `pull-request.md`를 가리킨다.
  - `branch.md`: 브랜치 종류 표(release 수정 브랜치 행 추가, 머지 방식은 빼고 `pull-request.md`를 가리킴), 작업 브랜치 이름, worktree(develop이 아닌 시작점 한 줄)만 남기고 release·hotfix 절차는 `deploy.md`를 가리킨다. `hotfix/<버전>`으로 고친다.
  - `CLAUDE.md`: "작업별로 따를 문서" 표에 운영 배포(release·hotfix) → `docs/conventions/deploy.md`를 더하고, spec-harness 절에 release·hotfix와 release 수정 브랜치의 작업은 `run` skill로 하지 않는다는 한 줄을 더한다.
  - `pull-request.md`: 모든 PR의 종류별 base·제목·머지 방식을 한 표로 정한다(작업 브랜치 → develop, release에서 딴 작업 브랜치 → release는 `<type>: <요약>`에 squash, `Merge main into release/<버전>`과 release·hotfix의 main·develop PR은 merge commit). release·hotfix 제목은 `Merge <브랜치> into <base>`. `--delete-branch` 예외 문장을 지운다.
  - `review.md`, `.claude/hooks/require-pre-pr-review.py`: release·hotfix 브랜치에서 develop으로 가는 PR은 pre-PR 리뷰에서 뺀다.
  - `cd.yml`: 배포 성공 뒤 머지 커밋 제목에서 버전을 읽어 `v<버전>` 태그와 GitHub Release를 만드는 job을 더한다.
  - `.github/workflows/deploy-version-check.yml`: main으로 가는 PR의 제목과 버전을 머지 전에 검사한다. 이 검사를 main ruleset의 필수 검사로 거는 것은 머지 뒤 사용자가 한다.
  - `ci.yml`·`cd.yml`: 최상위에 `permissions: contents: read`를 두고 쓰기 권한은 태그·Release job에만 준다.
- **제외**
  - ruleset 설정 변경
  - 버전을 커밋 제목으로 자동 계산하는 도구
  - dev 배포
  - 배포 job의 기존 단계와 배포 조건(CI 성공, main 최신 확인) 변경

## 요구사항 *(필수)*

### 기능 요구사항

- **FR-001**: `CLAUDE.md`와 `branch.md`는 main·develop·`release/**`·`hotfix/**`를 GitHub ruleset이 보호한다고 말하고, 각 ruleset이 막는 것(PR 필수 여부, 필수 검사, 삭제·force push 금지)이 실제 설정과 같아야 한다. 허용 머지 방식은 `pull-request.md`의 PR 종류 표가 맡는다.
- **FR-002**: `deploy.md`는 release에 고칠 것을 release에서 딴 브랜치의 PR로 넣는 순서와, release → main 충돌을 release 쪽에서 푸는 순서를 말해야 한다.
- **FR-003**: `deploy.md`는 버전이 SemVer를 따르고, API 계약(`docs/api-spec.md`)이 호환되지 않게 바뀌면 MAJOR, 호환되는 기능이 더해지면 MINOR, 호환되는 수정만 있으면 PATCH를 올린다고 말해야 한다. 첫 배포 버전은 `1.0.0`이다. hotfix는 main에 마지막으로 머지된 release·hotfix 버전에서 PATCH를 하나 올린다. 버전은 agent가 이 기준으로 제안하고 사용자가 확인한다.
- **FR-004**: hotfix 브랜치 이름은 `hotfix/<버전>`이어야 하고, 이 이름을 적은 문서가 모두 같아야 한다.
- **FR-005**: `pull-request.md`는 모든 PR의 종류별 base·제목·머지 방식을 정해야 한다. 작업 브랜치 PR(base develop, 그리고 release에서 딴 작업 브랜치의 base `release/<버전>`)은 제목 `<type>: <요약>`에 squash, `Merge main into release/<버전>` PR과 release·hotfix 브랜치의 main·develop PR은 merge commit이다. release·hotfix PR 제목은 `Merge <브랜치> into <base>`다. `--delete-branch` 예외 문장이 없어야 한다.
- **FR-006**: `review.md`는 release·hotfix 브랜치에서 develop으로 가는 PR과 base가 `release/**`인 PR을 pre-PR 리뷰 대상에서 빼야 하고, 이 PR들은 PR을 연 뒤의 Codex 리뷰와 risk score가 본다고 말해야 한다.
- **FR-007**: `require-pre-pr-review.py`는 head가 `release/`·`hotfix/`로 시작하는 develop PR 생성은 리뷰 기록 없이 통과시키고, 그 밖의 브랜치는 지금처럼 리뷰 기록이 없으면 막아야 한다.
- **FR-008**: CD는 배포 job이 성공한 실행에서만, 그 실행의 커밋 제목이 `Merge release/<버전> into main`이나 `Merge hotfix/<버전> into main`일 때 `v<버전>` 태그와 GitHub Release를 그 커밋에 만들어야 한다. 배포 job이 성공하지 않으면 만들지 않는다. 그 버전이 앞서 쓰인 버전 중 가장 큰 것보다 크지 않으면(같은 커밋에 이미 그 태그가 있는 경우는 빼고) 태그를 만들지 않고 실패한다. 앞서 쓰인 버전은 `vX.Y.Z` 태그와, 그 커밋보다 앞서 main에 머지된 release·hotfix 머지 커밋 제목의 버전이다.
- **FR-009**: `ci.yml`과 `cd.yml`은 최상위에서 `contents: read`만 주고, `contents: write`는 태그·Release를 만드는 job에만 있어야 한다.
- **FR-010**: `deploy.md`는 버전 태그를 CD만 붙인다고 말해야 한다. `branch.md`와 `deploy.md`에 CD 밖에서 태그를 붙이는 명령과 절차가 없어야 하고, 태그 job이 제목 형식이나 중복 태그 때문에 실패하면 태그 없이 두고 그 번호를 건너뛴다고 말해야 한다.
- **FR-011**: base가 main인 PR이 열리거나, 커밋이 push되거나, 제목이 바뀌면 `.github/workflows/deploy-version-check.yml`의 "배포 버전 검사"가 돌아야 한다. 제목이 `Merge release/<버전> into main`이나 `Merge hotfix/<버전> into main` 형식이 아니거나, 제목의 버전이 PR 브랜치 이름의 버전과 다르거나, `v<버전>` 태그가 이미 있거나, 그 버전이 가장 큰 `vX.Y.Z` 태그보다 크지 않으면 실패한다. 테스트는 돌리지 않는다.
- **FR-012**: `deploy.md`는 CD 워크플로가 한 번 돈 결과(GitHub Actions 탭 CD 목록의 한 줄, workflow run)가 무엇인지 풀어 말하고, 다시 실행은 실패로 끝난 줄에서 "Re-run failed jobs"로만 한다고 말해야 한다. "Re-run all jobs"나 성공한 줄의 다시 실행은 이미 성공한 배포까지 다시 돌려 운영 서버가 몇 초 멈춘다고 말해야 한다.
- **FR-013**: `deploy.md`는 머지 뒤 CD 테스트가 실패하면 우연한 실패는 "Re-run failed jobs"로 다시 돌리고, 코드가 깨졌으면 agent가 사용자에게 묻는다고 말해야 한다.
- **FR-014**: release·hotfix 절차, 버전, 태그는 `docs/conventions/deploy.md` 한 곳에, PR의 제목과 머지 방식은 `pull-request.md` 한 곳에 있어야 한다. `deploy.md`는 PR의 제목과 머지 방식을 적지 않고 `pull-request.md`를 가리켜야 하고, `branch.md`에는 그 절차가 없고 `deploy.md`를 가리켜야 한다. `CLAUDE.md`의 "작업별로 따를 문서" 표에 운영 배포(release·hotfix) → `docs/conventions/deploy.md` 줄이 있어야 한다.

## 핵심 엔티티 / 데이터 모델 *(데이터를 다루면 필수)*

- 해당 없음. 규칙 문서, GitHub Actions 워크플로, Claude Code hook만 바꾸고 애플리케이션 데이터·상태 전이·코드를 바꾸지 않는다.

## 완료 기준 *(필수)*

- **SC-001**: 바뀐 문서가 현재 ruleset 설정과 맞고 `doc-review` skill 검사를 통과한다.
- **SC-002**: hook에 base develop인 `gh pr create`를 넣었을 때 head가 `release/1.3.0`·`hotfix/1.3.1`이면 통과하고, `feature/x`이면 리뷰 기록 없이 막는다.
- **SC-003**: actionlint가 `ci.yml`·`cd.yml`에서 오류를 내지 않고, 태그 job이 배포 job 성공을 조건으로 갖고 `contents: write`를 가진 유일한 job이다.
- **SC-004**: 첫 release(`1.0.0`)를 배포한 뒤 `v1.0.0` 태그와 Release가 그 머지 커밋에 생긴다. main push가 있어야 확인되므로 머지 전에는 확인할 수 없다.
- **SC-005**: `deploy-version-check.yml`의 검사가 `Merge release/1.4.0 into main`(브랜치 `release/1.4.0`, 마지막 태그 `v1.3.0`)은 통과시키고, 형식이 틀린 제목, 브랜치와 다른 버전, 이미 있는 태그, 마지막 태그보다 작거나 같은 버전은 실패시킨다. main 대상 PR이 있어야 실제로 돌므로 머지 전에는 같은 판정 로직을 로컬에서 예시 값으로 돌려 확인한다.

## 확인 방법 *(필수 — Scenarios 단계가 채운다)*

`scenarios.md`에 있다.

## 제약사항 *(필수)*

- 배포 job의 단계, 배포 조건(CI 성공, main 최신 확인), concurrency 그룹은 바꾸지 않는다.
- CI를 부르는 job에는 비밀 값을 넘기지 않는다.
- PR 제목과 커밋 제목은 사용자가 쓰는 값이다. 워크플로 셸 명령에 `${{ }}`로 바로 넣지 않고 환경 변수로 넘긴다. 제목에 셸 명령이 섞여 있어도 실행되지 않게 하려는 것이다.
- `ci.yml`의 테스트 job 이름은 ruleset의 필수 검사 이름이다. 바꾸지 않는다.
- 머지된 ADR 본문은 고치지 않는다. `hotfix/<name>`을 정한 ADR `20261118-pr357-git-flow-release`는 Root Sync에서 ADR-L1로 대체된 것으로 표시한다.

## 가정 (Assumptions)

- 머지 커밋 제목은 PR 제목이다(저장소 설정 `merge_commit_title: PR_TITLE`). GitHub가 끝에 ` (#<PR 번호>)`를 붙일 수 있어 태그 job은 붙은 것과 안 붙은 것을 모두 받는다.
- GitHub Release 노트는 직전 Release부터 GitHub가 자동으로 만든 PR 목록으로 채운다.

## Clarifications

### Session 2026-12-15
- Q: 배포에 성공했는데 머지 커밋 제목에서 버전을 읽지 못하면 태그 job은 어떻게 하나 → A: 이유를 로그에 남기고 실패한다. 태그가 빠진 배포가 눈에 띄게 하려는 것이다. (근거: 사용자 선택)
- Q: 만들 태그가 이미 있으면 어떻게 하나 → A: 같은 커밋이면 아무것도 하지 않고 성공, 다른 커밋이면 기존 태그를 두고 실패한다. 버전 실수는 머지 전에 잡도록 main으로 가는 PR에 "배포 버전 검사"(`deploy-version-check.yml`)를 더한다. 버전 실수 때문에 운영을 되돌리지 않는다. (근거: 사용자 선택)
- Q: CD를 다시 돌리는 버튼은 언제 누르나 → A: 실패로 끝난 결과에서만 누른다. 성공한 최신 결과에서 누르면 같은 코드를 다시 빌드·배포하느라 운영 서버가 몇 초 멈추고, 같은 이름의 이미지가 다른 내용으로 덮일 수 있다. `deploy.md`에 "CD 실행"이 무엇인지와 함께 적는다. (근거: 사용자 선택)
- Q: hotfix 버전은 무엇에서 PATCH를 올리나 → A: main에 마지막으로 머지된 release·hotfix 버전에서 올린다. 머지됐지만 배포되지 않아 태그가 없는 release도 그 코드가 main에 들어 있기 때문이다. (근거: 사용자 선택)
- Q: release → main 충돌은 어디서 푸나 → A: release 쪽에서 푼다. release에서 딴 작업 브랜치에 main을 합쳐 release로 merge commit PR을 올린다. (근거: 사용자 선택)
- Q: 머지된 release가 배포되지 못했을 때 급한 hotfix는 어떻게 하나 → A: 머지 전에 테스트한 조합과 배포될 조합을 같게 맞춰(main이 바뀌었으면 release에 합쳐 CI를 다시 돌림) 이 상황을 줄인다. 그래도 생기면 우연한 실패는 CD를 다시 돌리고, 코드가 깨졌으면 agent가 사용자에게 묻는다. 급한 정도별 절차는 문서에 적지 않는다. (근거: 사용자 선택)
- Q: 버전·release·hotfix·태그 절차를 어느 문서에 두나 → A: 새 `docs/conventions/deploy.md`에 모은다. `branch.md`는 작업 브랜치를 만들 때마다 읽는 문서라 배포 때만 필요한 절차를 빼고 가리키기만 한다. `release.md`는 `release/` 브랜치만 다루는 문서로 읽혀 고르지 않았다. (근거: 사용자 선택)
- Q: 삭제가 막힌 release·hotfix 브랜치를 어떻게 하나 → A: 이 작업에서는 그대로 둔다. 지우는 것은 나중에 사용자가 직접 하거나 agent에게 시킨다. (근거: 사용자 선택)
- 점검 항목 재스캔: 보안에서 PR 제목·커밋 제목을 셸에 바로 넣으면 명령이 섞여 실행될 수 있어 환경 변수로 넘긴다는 제약을 더했다. 완료 신호에서 배포 버전 검사를 확인할 기준(SC-005)을 더했다. 데이터 모델·상태 전이·결제·인증은 건드리지 않는다.
- Q: 배포 버전 검사는 무엇을 쓰인 버전으로 보나 → A: `vX.Y.Z` 태그와 main에 머지된 release·hotfix 머지 커밋 제목의 버전을 함께 본다. 태그는 배포 뒤에야 생겨, 태그만 보면 머지됐지만 배포 전인 번호를 다시 쓰거나 그보다 낮은 번호가 통과하기 때문이다. 태그 job도 가장 큰 태그보다 크지 않은 버전이면 태그를 만들지 않고 실패한다. (근거: 사용자 선택, Analyze 지적)
- Q: 배포는 성공하고 태그 job만 실패하면 어떻게 하나 → A: 다시 실행은 언제나 "Re-run failed jobs"로 해서 실패한 job과 그 뒤 job만 다시 돌린다. 잠깐 생긴 오류는 이것으로 태그 job만 다시 돈다. 제목 형식이나 중복 태그로 실패하면 손으로 붙이지 않고 그 번호를 건너뛴다. 태그는 CD만 붙여야 "태그가 있으면 운영에 나간 커밋"이 늘 맞기 때문이다. (근거: 사용자 선택, Analyze 지적)
- Q: release에 들어가는 수정 PR(base `release/**`)도 pre-PR 리뷰를 하나 → A: 하지 않는다. release·hotfix의 develop PR도 빠지므로 이 수정은 로컬 pre-PR 리뷰를 거치지 않고, PR을 연 뒤의 Codex 리뷰와 risk score가 본다. 리뷰 대상에 넣으려면 develop과 비교하는 `pre-pr-review` skill까지 고쳐야 해 이번 범위를 넘는다. (근거: 사용자 선택, Analyze 지적)
- Q: release·hotfix가 걸린 PR의 제목과 머지 방식은 어디에 적나 → A: `pull-request.md`가 모든 PR의 종류별 base·제목·머지 방식을 한 표로 맡고, `deploy.md`는 버전·배포 순서·CD와 태그만 맡아 PR 규칙은 가리키기만 한다. 문서마다 답하는 질문을 하나로 두어(`branch.md` 어떤 브랜치를 어디로, `pull-request.md` PR 하나를 어떻게, `deploy.md` 운영에 어떻게 내보내나) 같은 규칙이 두 곳에 생기지 않게 한다. (근거: 사용자 선택, Analyze 지적)
- Q: 태그 job은 무엇을 앞서 쓰인 버전으로 보나 → A: `vX.Y.Z` 태그와 머지 커밋 제목을 함께 본다. 제목은 그 실행 커밋보다 앞선 main 머지 커밋(first-parent 조상, 자기 자신 제외)만 본다. 태그만 보면 먼저 열어 둔 hotfix가 아직 배포 전인 더 높은 release 코드까지 담아 배포될 때 낮은 번호 태그가 붙는다. main 최신을 기준으로 하면 배포 뒤 들어온 머지 때문에 정상 배포가 태그를 못 받는다. (근거: 사용자 선택, Analyze 지적)
- Q: release 수정·hotfix 작업도 spec-harness `run` skill로 하나 → A: 하지 않는다. `run` skill은 설정상 develop에서 브랜치를 따므로 release·main에서 따야 하는 이 작업과 맞지 않는다. `CLAUDE.md` spec-harness 절에 적고, `branch.md` 표에 release 수정 브랜치 행과 worktree 시작점을 더한다. 배포 직전의 작은 수정이고 PR을 연 뒤 Codex 리뷰와 risk score가 본다. (근거: 사용자 선택, Analyze 지적)
- Q: 겹친 머지와 배포 안 된 release까지 문서와 검사로 막나 → A: 줄인다. CD가 실제로 머지된 main으로 테스트한 뒤에만 배포하므로 머지 직전 확인 절차는 빼고, 배포 버전 검사는 태그만 본다. 배포 안 된 release 뒤 hotfix 번호 예시도 뺀다. 이 경우들은 드물고 생기면 CD나 태그 job이 눈에 보이게 실패한다. 아무도 모르게 잘못된 결과가 남는 경우(낮은 번호 태그)만 태그 job이 머지 기록까지 보아 막는다. 이 항목이 앞선 '머지된 release가 배포되지 못했을 때' 답 전체와, '배포 버전 검사는 무엇을 쓰인 버전으로 보나' 답에서 배포 버전 검사가 머지 기록을 본다는 부분을 대신한다. 'hotfix 버전' 답은 그대로다. (근거: 사용자 선택)
