# PR 컨벤션

## 제목과 본문

PR 종류마다 base·제목·머지 방식이 정해져 있다. 브랜치 종류는 [branch.md](branch.md)에 있다.

| PR | head → base | 제목 | 머지 방식 |
| --- | --- | --- | --- |
| 작업 브랜치 | 작업 브랜치 → `develop` | `<type>: <요약>` | squash |
| release 수정 | release에서 딴 작업 브랜치 → `release/<버전>` | `<type>: <요약>` | squash |
| release에 main 합치기 | release에서 딴 작업 브랜치(main을 합침) → `release/<버전>` | `Merge main into release/<버전>` | merge commit |
| release·hotfix | `release/<버전>`·`hotfix/<버전>` → `main`·`develop` | `Merge <브랜치> into <base>` (예: `Merge release/1.4.0 into main`) | merge commit |

merge commit으로 머지하는 PR을 squash로 머지하면 커밋이 새로 만들어져 git이 같은 커밋으로 알아보지 못하고, 다음 배포나 다음 합치기에서 같은 충돌이 다시 난다. main으로 가는 PR 제목은 CD가 태그에 붙일 버전을 읽는 데 쓰고, "배포 버전 검사"가 머지 전에 형식과 버전을 본다. 배포 순서는 [deploy.md](deploy.md)에 있다.

- `<type>: <요약>`의 type은 [commit.md](commit.md)의 타입 표를 따르고 여러 종류의 커밋이 섞이면 PR의 주된 목적으로 고른다. 요약은 명사형으로 쓰고 마침표를 찍지 않는다. `type:`을 포함해 50자 이내다. 예: `feat: 상품 조회 API 추가`
- 본문은 `.github/pull_request_template.md`를 따른다.
- PR 본문과 댓글에는 재리뷰 요청 댓글(`@codex review` 한 줄) 말고는 `@codex`를 쓰지 않는다. Codex가 작업 요청으로 읽어, Codex 작업 환경(environment)을 먼저 만들라는 안내만 남기고 리뷰하지 않는다.
- 작업이 끝나지 않았거나 머지 전에 끝내야 할 일이 남았으면 draft로 올리고 리뷰할 수 있게 되면 ready로 바꾼다.
- PR을 올리기 전에 [review.md](review.md)의 pre-PR 리뷰를 한 번 한다.

---

## 머지

PR을 만들 때와 머지하기 전에 spec 폴더(Root Sync 뒤에는 `_archive`)의 `common-handling-checks.md`와 PR 본문의 "확인이 필요한 공통 처리"를 본다. 체크되지 않은 항목이 있으면 사용자에게 보고하고, 확인받기 전에는 머지하지 않는다([exception.md](exception.md)).

squash로 머지하는 PR은 PR 제목을 squash 커밋의 제목으로, 각 커밋의 메시지(제목과 본문)를 본문으로 남긴다. base를 받아 오며 생긴 머지 커밋(`Merge branch ...`, `Merge remote-tracking branch ...`)은 뺀다. GitHub 화면의 기본 본문은 이 머지 커밋까지 넣으므로 아래 명령으로 머지한다.

```bash
R=KimYeonWook511/commerce-server
HEAD=$(gh pr view <N> -R $R --json headRefOid -q .headRefOid) \
  && COMMITS=$(gh api "repos/$R/pulls/<N>/commits" --paginate --slurp) \
  && BODY=$(jq -r '[.[][].commit.message | sub("\\s+$"; "")
       | select(startswith("Merge branch") or startswith("Merge remote-tracking branch") | not)]
       | if length == 1 then .[0] else map("* " + .) | join("\n\n") end' <<<"$COMMITS") \
  && gh pr merge <N> -R $R --squash --delete-branch --body "$BODY" --match-head-commit "$HEAD"
```

- `&&`로 잇는 것은 조회가 실패하면 빈 본문으로 머지되기 때문이다.
- head를 먼저 조회해 `--match-head-commit`에 넘기므로, 그 뒤 push된 커밋이 검토 없이 들어가지 않는다.
- 커밋 메시지를 `gh pr view`의 `messageHeadline`이 아니라 REST API에서 받는 것은 `messageHeadline`은 72자를 넘는 제목을 잘라서 주기 때문이다.
- `-R`을 붙이면 `gh`가 원격 브랜치만 지우고 로컬 브랜치는 건드리지 않는다. 로컬 브랜치는 worktree에 체크아웃돼 있어 `gh`가 지울 수 없다.
- base가 앞서 있어 머지가 막히면 `gh pr update-branch <N>`으로 base를 반영하고 CI를 다시 기다린다. `release/**`는 PR 브랜치가 release 최신을 담아야 머지된다.
- agent가 머지해도 되는 시점은 `.spec-harness/config.json`의 `merge.agent`가 정한다.

merge commit으로 머지하는 PR은 아래 명령으로 머지한다.

```bash
gh pr merge <N> -R $R --merge --match-head-commit "$(gh pr view <N> -R $R --json headRefOid -q .headRefOid)"
```

---

## 머지한 뒤

이 저장소의 `pr-merge-cleanup` skill로 develop을 받고 머지된 브랜치의 worktree와 로컬 브랜치를 지운다.
