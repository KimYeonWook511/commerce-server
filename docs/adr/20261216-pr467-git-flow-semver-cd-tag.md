# git flow로 운영하고, 배포 버전은 SemVer로 정해 CD가 배포에 성공한 머지 커밋에 태그와 GitHub Release를 만든다

- Status: accepted
- Date: 2026-12-16

## Context

- git flow 결정은 hotfix 브랜치를 `hotfix/<name>`으로 정했고, 첫 배포의 버전과 시점은 따로 정한다고 미뤄 두었다. 버전을 무엇으로 올리는지 기준도 없었다.
- 태그는 사람이 배포 성공을 확인한 뒤 손으로 붙였다. 배포되지 않은 커밋에 붙이거나 빠뜨리기 쉽다.
- release를 고칠 작업 브랜치를 어디서 따서 어디로 보내는지, release와 main이 충돌하면 어디서 푸는지 정해져 있지 않았다.
- 머지는 CD의 concurrency 그룹 밖에서 일어나고 태그는 배포가 끝나야 생긴다. 그래서 태그만 보면, release가 머지되어 배포되기 전에 hotfix가 머지됐을 때 더 높은 버전의 코드까지 담은 배포에 낮은 번호가 붙을 수 있다.

## Decision

브랜치는 git flow로 운영하고 release·hotfix만 main에 merge commit으로 머지한다.

**git flow를 따른다.** 작업 브랜치(`feature/`·`fix/`·`docs/`·`chore/`·`refactor/`·`test/`)는 develop에서 따서 develop에 squash로 머지한다. 배포 전에 release에 넣을 수정은 `release/<버전>`에서 딴 작업 브랜치에서 고쳐 그 release에 squash로 머지한다. 배포는 develop에서 딴 `release/<버전>`을, 운영 긴급 수정은 main에서 딴 `hotfix/<버전>`을 main에 머지한다.

**release·hotfix PR은 merge commit으로 머지한다.** 이를 위해 저장소 설정에서 merge commit을 허용한다. hotfix는 develop에도 merge commit으로 반영한다. release → main PR이 충돌로 막히면 release에서 딴 작업 브랜치에서 main을 합쳐 풀고, 그 PR도 merge commit으로 release에 머지한다. 그 밖의 작업 브랜치 PR은 squash로 머지한다. 머지 명령은 PR 컨벤션의 형태를 따른다.

**버전은 SemVer(`MAJOR.MINOR.PATCH`)이고 API 계약 기준으로 올린다.** 첫 버전은 `1.0.0`이다. hotfix는 main에 마지막으로 머지된 release·hotfix 버전에서 PATCH를 하나 올린다. agent가 버전을 제안하고 사용자가 확인한다.

**release·hotfix PR 제목은 `Merge <브랜치> into <base>`다.** main으로 가는 PR은 "배포 버전 검사"를 거친다. 제목 형식, 브랜치와 같은 버전, 태그가 아직 없음, 가장 큰 `vX.Y.Z` 태그보다 큰 버전인지 본다.

**배포한 main 커밋에는 `v<MAJOR.MINOR.PATCH>` 태그를 붙인다.** 태그는 CD만 붙인다. 배포 job이 성공하면 태그 job이 머지 커밋 제목의 버전으로 `v<버전>` 태그와 GitHub Release를 만든다. 같은 커밋에 태그가 있으면 성공으로 끝낸다. 다른 커밋에 있거나, 버전을 읽지 못하거나, 앞서 쓰인 가장 큰 버전(태그와 그 커밋 앞의 main 머지 기록)보다 크지 않으면 운영은 그대로 두고 태그 없이 실패한다. 그 번호는 건너뛴다.

**CD를 다시 돌릴 때는 실패한 줄에서 "Re-run failed jobs"로만 한다.**

### 검토했으나 채택하지 않은 안

- **release도 squash로 머지하고, 배포할 때마다 main을 develop에 되돌려 반영하는 안.** 배포 한 번에 PR이 둘 필요하고, 되돌리는 PR을 빠뜨리면 히스토리가 다시 갈라진다.
- **release 브랜치 없이 develop을 바로 main에 PR하는 안.** 배포 직전에 고칠 것이 생기면 그동안 develop에 들어온 다른 변경까지 함께 배포된다.
- **날짜와 커밋으로 태그를 만드는 안**(예: `prod-20261215-ab12cd3`). 사람이 번호를 정할 필요는 없지만, API를 쓰는 쪽이 하위 호환이 깨졌는지 번호로 알 수 없다.
- **사람이 계속 손으로 태그를 붙이는 안.** 배포 결과를 확인하는 단계를 빠뜨리면 배포되지 않은 커밋에 태그가 붙는다.
- **태그가 이미 다른 커밋에 있으면 옮기는 안.** 이미 배포된 버전의 기록이 바뀐다.
- **태그 job이 실패하면 운영을 되돌리는 안.** 배포된 코드는 테스트를 통과했다. 태그 하나 때문에 운영을 내리면 손해가 더 크다.
- **release·hotfix를 한 번에 하나만 머지·배포한다는 규칙을 두는 안.** 급한 hotfix를 막을 수 있고, 겹쳤을 때 CD가 실제로 머지된 main으로 테스트한 뒤 배포하고 태그 job이 번호 순서를 지킨다.
- **main PR을 머지하기 직전에 main이 바뀌었으면 release에 합쳐 CI를 다시 돌리는 안.** CD가 이미 머지된 main으로 테스트한 뒤에만 배포하므로, 테스트하지 않은 조합이 운영에 나가지 않는다.

## Consequences

- 태그가 배포 성공 뒤에 CD에서만 생겨, 태그가 있으면 그 커밋이 운영에 나갔다는 뜻이 된다. 버전 판정은 머지 전 검사와 태그 job이 같은 스크립트를 쓰고, 태그 job이 앞선 머지 기록까지 보므로 겹친 머지에서도 번호가 거꾸로 붙지 않는다.
- 저장소가 merge commit을 허용하므로, 작업 브랜치 PR을 실수로 merge commit으로 머지할 수 있다.
- 배포할 때 PR 제목을 정해진 형식으로 써야 한다. 틀리면 배포 버전 검사가 실패한다. 이 검사를 필수 검사로 걸어야 머지가 막히며, 거는 것은 머지 뒤 ruleset에서 한다.
- 배포되지 않은 release의 번호와, 태그 job이 실패한 배포의 번호는 태그 없이 건너뛴다.
- release 수정 PR과 release·hotfix의 develop PR은 pre-PR 리뷰를 거치지 않고, PR을 연 뒤의 Codex 리뷰와 risk score가 본다.
- `release/**`·`hotfix/**` 브랜치는 삭제가 막혀 원격에 계속 남는다.
- 첫 배포의 시점은 정하지 않았다.
