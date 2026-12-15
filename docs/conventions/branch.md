# 브랜치 컨벤션

## 브랜치 종류

git flow를 따른다.

| 브랜치 | 담는 것 | 따는 곳 → 머지하는 곳 |
| --- | --- | --- |
| `main` | 운영에 배포된 코드. push되면 CD 워크플로(`.github/workflows/cd.yml`)가 CI(두 테스트)를 돌리고, 통과해야 운영에 배포한다 | - |
| `develop` | 다음 배포에 들어갈 코드 | - |
| 작업 브랜치(`feature/<name>` 등) | 기능·수정·문서·설정 작업 하나 | develop → develop (squash) |
| `release/<버전>` | 배포 준비 | develop → main (merge commit) |
| `hotfix/<name>` | 운영 긴급 수정 | main → main과 develop (merge commit) |

`main`·`develop`은 GitHub branch protection이 보호한다(PR 필수, 관리자 예외 없음, force push·삭제 금지). 머지 방식이 왜 갈리는지와 머지 명령은 [pull-request.md](pull-request.md)에 있다.

---

## 작업 브랜치 이름

- `<type>/<name>` 형식이고 `name`은 kebab-case다. 예: `feature/order-cancel`, `fix/auth-token-expiry`
- spec-harness의 `implement` skill로 기능 spec을 구현하거나 기능 spec대로 버그를 고치는 브랜치는 `name`을 `F02-v7-<작업 제목>`처럼 기능 번호와 버전으로 시작하고, 기능 번호의 `F`는 대문자로 쓴다.
- `type`은 `feature`·`fix`·`docs`·`chore`·`refactor`·`test` 중 하나다. 고르는 기준은 [commit.md](commit.md)의 타입 표와 같다. 단 `feat` 커밋을 담는 브랜치는 `feature/`로 쓴다.
- 브랜치 하나에는 작업 의도 하나만 담는다. spec-harness의 phase 번호는 브랜치 이름에 넣지 않는다.

---

## worktree

브랜치는 `git worktree add`로 만든다. 지금 체크아웃을 바꾸지 않고 별도 폴더에서 작업할 수 있기 때문이다. `git switch -c`와 `git checkout -b`는 쓰지 않는다.

```bash
git worktree add worktrees/<type>-<name> -b <type>/<name> develop
cd worktrees/<type>-<name>
```

폴더 이름은 브랜치 이름의 `/`를 `-`로 바꾼 것이다(`feature/order-cancel` → `worktrees/feature-order-cancel`). `worktrees/`는 `.gitignore`에 있다. 머지한 뒤 정리는 [pull-request.md](pull-request.md)의 "머지한 뒤"를 따른다.

---

## 배포 (release)

1. develop에서 `release/<버전>`을 딴다. 버전은 `MAJOR.MINOR.PATCH` 형식이다(예: `release/1.2.0`).
2. 배포 전에 고칠 것이 있으면 release 브랜치에서 고친다. 새 기능은 넣지 않는다.
3. release 브랜치에서 base `main`으로 PR을 올려 merge commit으로 머지한다. main에 push되면 CD가 CI(두 테스트)를 돌리고, 통과해야 운영에 배포한다.
4. 그 PR의 머지 커밋에서 돈 CD 실행이 배포에 성공한 것을 확인한 뒤 그 머지 커밋에 태그를 붙인다. 최신이 아니라서 배포되지 않은 머지 커밋에는 태그를 붙이지 않고 그 버전 번호는 건너뛴다: `git fetch origin && git tag v<버전> $(gh pr view <PR 번호> --json mergeCommit --jq .mergeCommit.oid) && git push origin v<버전>`
5. release 브랜치에서 고친 것이 있으면 같은 브랜치에서 base `develop`으로 PR을 올려 merge commit으로 머지한다.

---

## 긴급 수정 (hotfix)

1. main에서 `hotfix/<name>`을 딴다.
2. 고친 뒤 base `main`으로 PR을 올려 merge commit으로 머지한다. 태그는 PATCH를 하나 올린 버전으로, 그 PR의 머지 커밋에서 돈 CD 실행이 배포에 성공한 것을 확인한 뒤 그 머지 커밋에 붙인다. 최신이 아니라서 배포되지 않은 머지 커밋에는 태그를 붙이지 않는다.
3. 같은 브랜치에서 base `develop`으로 PR을 올려 merge commit으로 머지한다. develop에도 같은 수정이 들어가야 다음 배포에서 되살아나지 않는다.
