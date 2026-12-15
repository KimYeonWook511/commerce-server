# 브랜치는 git flow로 운영하고 release·hotfix만 main에 merge commit으로 머지한다

- Status: superseded by [20261216-pr467-git-flow-semver-cd-tag](20261216-pr467-git-flow-semver-cd-tag.md)
- Date: 2026-11-18
- 대체 설명: hotfix 브랜치 이름을 버전으로 바꾸고, release를 고치는 작업 브랜치를 더하고, 첫 버전을 정하고, 태그를 CD가 붙이게 했다.

## Context

CD는 main에 push될 때 운영에 배포한다. 그런데 규칙 문서에는 "PR base는 develop"만 있고 develop을 main에 올리는 절차가 없어서, main은 1월 이후 반영되지 않았고 develop이 189커밋 앞서 있었다. 또 저장소는 squash 머지만 허용했는데, develop을 main에 squash로 넣으면 커밋이 새 커밋 하나로 다시 만들어져 git이 develop의 커밋과 다르게 보고 다음 배포에서 충돌한다.

## Decision

**git flow를 따른다.** 작업 브랜치(`feature/`·`fix/`·`docs/`·`chore/`·`refactor/`·`test/`)는 develop에서 따서 develop에 squash로 머지한다. 배포는 develop에서 딴 `release/<버전>`을, 운영 긴급 수정은 main에서 딴 `hotfix/<name>`을 main에 머지한다.

**release·hotfix PR은 merge commit으로 머지한다.** 이를 위해 저장소 설정에서 merge commit을 허용한다. 작업 브랜치 PR은 계속 squash로 머지한다.

**배포한 main 커밋에는 `v<MAJOR.MINOR.PATCH>` 태그를 붙인다.** hotfix는 develop에도 merge commit으로 반영한다.

### 검토했으나 채택하지 않은 안

**release도 squash로 머지하고, 배포할 때마다 main을 develop에 되돌려 반영하는 안.** 배포 한 번에 PR이 둘 필요하고, 되돌리는 PR을 빠뜨리면 히스토리가 다시 갈라진다.

**release 브랜치 없이 develop을 바로 main에 PR하는 안.** 배포 직전에 고칠 것이 생기면 그동안 develop에 들어온 다른 변경까지 함께 배포된다.

## Consequences

- 저장소가 merge commit을 허용하게 되어, 작업 브랜치 PR을 실수로 merge commit으로 머지할 수 있다. 머지 명령은 PR 컨벤션의 형태를 따른다.
- 배포할 때마다 release 브랜치, PR, 태그를 만드는 단계가 생긴다.
- 첫 배포의 버전과 시점은 따로 정한다.
