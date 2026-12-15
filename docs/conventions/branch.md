# 브랜치 컨벤션

## 브랜치 종류

git flow를 따른다.

| 브랜치 | 담는 것 | 따는 곳 → 보내는 곳 |
| --- | --- | --- |
| `main` | 운영에 배포된 코드. push되면 CD 워크플로(`.github/workflows/cd.yml`)가 CI(두 테스트)를 돌리고, 통과해야 운영에 배포한다 | - |
| `develop` | 다음 배포에 들어갈 코드 | - |
| 작업 브랜치(`feature/<name>` 등) | 기능·수정·문서·설정 작업 하나 | develop → develop |
| release 수정 브랜치(release에서 딴 작업 브랜치) | 배포 전 release에 넣는 수정, release에 main 합치기 | `release/<버전>` → `release/<버전>` |
| `release/<버전>` | 배포 준비 | develop → main |
| `hotfix/<버전>` | 운영 긴급 수정 | main → main과 develop |

release 수정 브랜치의 이름은 아래 "작업 브랜치 이름"을 따른다. release·hotfix를 따고 배포하는 절차는 [deploy.md](deploy.md)에 있다.

`main`·`develop`·`release/**`·`hotfix/**`는 GitHub ruleset이 보호하고, 관리자를 포함해 우회할 수 있는 사람은 없다.

| ruleset | 막는 것 | 필수 검사 |
| --- | --- | --- |
| `main`·`develop`·`release/**` | 삭제, force push, PR 없이 바꾸기 | 단위/슬라이스 테스트, 통합 테스트 |
| `hotfix/**` | 삭제, force push | 없음 |

`release/**`는 PR 브랜치가 release 최신을 담아야 머지된다. 머지 방식이 왜 갈리는지와 머지 명령은 [pull-request.md](pull-request.md)에 있다.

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

release 수정 브랜치는 `develop` 자리에 `origin/release/<버전>`을, hotfix는 `origin/main`을 쓴다.

폴더 이름은 브랜치 이름의 `/`를 `-`로 바꾼 것이다(`feature/order-cancel` → `worktrees/feature-order-cancel`). `worktrees/`는 `.gitignore`에 있다. 머지한 뒤 정리는 [pull-request.md](pull-request.md)의 "머지한 뒤"를 따른다.
