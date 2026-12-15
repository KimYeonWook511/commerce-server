# 운영 배포 컨벤션

운영 배포는 `release/<버전>`이나 `hotfix/<버전>`을 main에 머지해서 한다. 브랜치 종류와 worktree 만드는 법은 [branch.md](branch.md)에 있다.

---

## 버전

- 버전은 SemVer `MAJOR.MINOR.PATCH`이고 API 계약(`docs/api-spec.md`)을 기준으로 올린다.
  - 호환되지 않게 바뀌면 MAJOR
  - 호환되는 기능이 더해지면 MINOR
  - 호환되는 수정만 있으면 PATCH
- 첫 배포 버전은 `1.0.0`이다.
- hotfix는 main에 마지막으로 머지된 release·hotfix 버전에서 PATCH를 하나 올린다. 머지됐지만 배포되지 않은 release도 그 코드가 main에 들어 있으므로 센다.
- agent가 이 기준으로 버전을 제안하고 사용자가 확인한다.

---

## release

각 PR의 제목과 머지 방식은 [pull-request.md](pull-request.md)의 "PR 종류"를 따른다.

1. develop에서 `release/<버전>`을 딴다. worktree는 [branch.md](branch.md)의 "worktree"를 따른다.
2. 배포 전에 고칠 것은 release에서 딴 작업 브랜치에서 고쳐 base `release/<버전>` PR로 넣는다. release 브랜치는 ruleset상 PR로만 바뀐다. 새 기능은 넣지 않는다.
3. `release/<버전>`에서 base `main` PR을 올린다. "배포 버전 검사"가 제목과 버전을, CI가 테스트를 본다.
4. CI와 배포 버전 검사가 통과하면 머지한다.
5. release에서 고친 것이 있으면 같은 브랜치에서 base `develop` PR을 올려 머지한다.

---

## hotfix

1. main에서 `hotfix/<버전>`을 딴다.
2. 고친 뒤 base `main` PR을 올리고, CI와 배포 버전 검사가 통과하면 머지한다.
3. 같은 브랜치에서 base `develop` PR을 올려 머지한다. develop에도 같은 수정이 들어가야 다음 배포에서 되살아나지 않는다.

---

## 충돌

- release → main PR에서 GitHub가 충돌로 머지를 막으면 release 쪽에서 푼다. release에서 작업 브랜치를 따서 main을 합치고 충돌을 푼 뒤 base `release/<버전>` PR로 넣는다. main 쪽에서만 풀면 다음 release에서 같은 곳이 다시 부딪힌다.
- hotfix 브랜치는 PR 없이 push할 수 있어 main을 바로 합쳐 push한다.

---

## 배포와 태그

- main에 머지되면 CD(`.github/workflows/cd.yml`)가 CI(두 테스트) → main 최신 확인 → 배포 → 버전 태그 순으로 돈다.
- 배포에 성공하면 CD의 "버전 태그" job이 머지 커밋 제목에서 버전을 읽어 그 커밋에 `v<버전>` 태그와 GitHub Release를 만든다. Release 노트는 직전 Release 뒤로 머지된 PR 목록이다.
- 태그는 CD만 붙인다. 사람도 agent도 손으로 붙이지 않는다. 그래야 태그가 있는 커밋은 운영에 나간 커밋이다.
- 배포되지 않은 머지 커밋에는 태그가 생기지 않고, 그 버전 번호는 태그 없이 건너뛴다.
- 태그 job이 GitHub 응답 오류처럼 잠깐 생긴 문제로 실패하면 아래 "CD 다시 실행과 머지 뒤 실패"대로 "Re-run failed jobs"를 눌러 태그 job만 다시 돌린다.
- 제목에서 버전을 읽지 못했거나, 같은 태그가 다른 커밋에 있거나, 버전이 앞서 쓰인 가장 큰 버전보다 크지 않아 태그 job이 실패하면 운영은 그대로 두고 태그 없이 그 번호를 건너뛴다.

---

## CD 다시 실행과 머지 뒤 실패

- main에 push될 때마다 CD 워크플로가 한 번 돌고, 그 결과가 GitHub Actions 탭의 CD 목록에 한 줄로 남는다(GitHub 용어로 workflow run). 그 줄을 열면 같은 커밋으로 다시 돌리는 "Re-run jobs" 버튼이 있고, 누르면 "Re-run failed jobs"(실패한 job과 그 뒤 job만)와 "Re-run all jobs"(전부)가 나온다.
- 다시 실행은 실패(빨강)로 끝난 줄에서 "Re-run failed jobs"로만 한다. 예: 테스트가 우연히 실패했거나, 배포 중 서버 접속이 끊겼을 때.
- "Re-run all jobs"나 성공(초록)으로 끝난 줄의 다시 실행은 이미 성공한 배포까지 다시 빌드하고 배포하느라 운영 서버가 몇 초 멈춘다.
- 머지 뒤 CD 테스트가 실패해 main이 운영보다 앞선 채 배포되지 않으면, 우연한 실패는 "Re-run failed jobs"로 다시 돌리고, 코드가 깨졌으면 agent가 사용자에게 어떻게 할지 묻는다.
