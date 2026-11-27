---
name: risk-score
description: 열린 PR의 head 커밋을 새 subagent가 diff만 보고 risk score 기준으로 평가하게 하고, 결과를 PR의 risk score 댓글 하나로 쓰거나 고치고 단계 라벨을 붙이는 skill. PR을 만든 직후, 열린 PR에 push한 직후, "risk score 매겨줘", "risk-score" 요청에 쓴다.
---

# risk score 평가

기준과 평가하는 때는 `docs/conventions/review.md`의 "risk score"에 있다. 평가는 이 대화가 아니라 새 subagent가 한다. 이 대화는 PR을 만든 맥락을 알고 있어 점수가 그쪽으로 끌리기 때문이다.

---

## 1. 평가할 커밋을 정한다

```bash
gh pr view --json number,state,headRefOid,baseRefName
git status --short
git rev-parse HEAD
```

- 열린 PR이 없으면 평가하지 않고 끝낸다.
- 평가하기 전에 점수 없이 "평가 중"이라고만 적은 자리 맡기 댓글을 단다. risk score 댓글이 이미 있으면 스크립트는 새로 달지 않는다. 댓글은 처음 단 자리에 남으므로, PR을 만들자마자 달면 몇 분 뒤 달리는 Codex 요약 댓글보다 위에 온다.

  ```bash
  python3 .claude/skills/risk-score/post_comment.py <PR 번호> --placeholder
  ```

- 작업 트리가 깨끗하고 로컬 HEAD가 PR의 `headRefOid`와 같아야 한다. subagent가 저장소 파일을 읽어 판단하므로, 다르면 사용자에게 알리고 멈춘다.
- `git fetch origin <baseRefName>`으로 base를 최신으로 받는다.

---

## 2. subagent에게 평가를 맡긴다

Agent 도구로 `general-purpose` subagent를 새로 띄운다. 아래 프롬프트의 `<…>`만 채워 그대로 넘긴다.

```text
저장소 <작업 폴더 절대 경로>의 변경 하나를 risk score 기준으로 평가한다.

- 기준: docs/conventions/review.md의 "risk score" 절을 읽고 그대로 따른다.
- 대상: git diff origin/<base>...<head 커밋>. 파일 수·줄 수는 git diff --shortstat으로 센다. 동작을 판단하려면 저장소 파일을 읽는다.
- gh 명령을 쓰지 않고 파일을 고치지 않는다.
- summary는 불릿으로 그릴 문자열 목록이다. 첫 줄은 무엇을 하는 변경인지, 그다음은 점수가 붙은 축마다 이유를 한 줄씩 쓰고, 점수가 없는 축은 한 줄로 묶는다. 한 줄은 짧은 한 문장이고 쉼표로 여러 내용을 잇지 않는다. 파일 이름을 나열하지 않는다.

마지막 답은 아래 JSON 하나만 낸다. axes의 값은 축별 점수(정수)다.
{"commit": "<head 커밋 40자>",
 "summary": ["무엇을 하는 변경인지", "<축 이름>: 점수가 붙은 이유", "점수가 없는 축"],
 "axes": {"security": 0, "scope": 0, "breaking": 0, "tests": 0, "migration": 0}}
```

---

## 3. 확인하고 댓글·라벨로 쓴다

subagent가 낸 JSON을 scratchpad 파일로 저장하고 스크립트에 넘긴다.

```bash
python3 .claude/skills/risk-score/post_comment.py <PR 번호> <JSON 파일>
```

스크립트는 축·점수 범위·요약과 평가한 커밋이 지금 PR head인지 확인한 뒤 1단계의 댓글을 고치고, 단계 라벨 하나만 남도록 risk 라벨을 바꿔 붙인다.

- 형식 오류면 같은 subagent에게 오류를 보여 주고 JSON만 다시 받는다.
- 평가한 커밋이 head가 아니면(그사이 push됐으면) 1단계부터 다시 한다.
- 저장소에 라벨이 없다는 오류면 댓글은 고쳐졌고 라벨만 못 붙인 것이다. 사용자에게 알린다.

끝나면 사용자에게 합계·단계와 댓글 링크를 알린다. 점수를 이 대화에서 고치지 않는다. 기준이 잘못됐다고 보이면 review.md를 고칠지 사용자에게 묻는다.
