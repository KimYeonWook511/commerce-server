"""risk-score skill의 평가 결과(JSON)를 확인하고 PR의 risk score 댓글로 쓴다. 댓글이 이미 있으면 고친다.

    python3 post_comment.py <PR 번호> --placeholder
    python3 post_comment.py <PR 번호> <평가 JSON 파일> [--dry-run]

--placeholder는 risk score 댓글이 없을 때만 "평가 중" 댓글을 단다.
축 이름·최대 점수·단계 구간은 docs/conventions/review.md의 "risk score"와 같아야 한다.
"""
import json
import re
import subprocess
import sys

AXES = (  # (키, 표에 쓸 이름, 최대 점수). 이름은 review.md의 점수 기준 제목과 같다
    ('security', '🔐 보안·위험영역', 30),
    ('scope', '📏 변경 규모', 20),
    ('breaking', '💥 호환성 깨짐', 20),
    ('tests', '✅ 테스트 부족', 15),
    ('migration', '🗃️ DB·배포 변경', 15),
)
LEVELS = (  # (점수 상한, 단계, 할 일). 단계 앞의 동그라미 색은 review.md의 단계 표와 같다
    (15, '🟢 `risk:low`', 'Codex 리뷰만 본다'),
    (35, '🟡 `risk:medium`', '사람이 diff를 한 번 훑는다'),
    (60, '🟠 `risk:high`', '사람이 요약에 적힌 위험한 부분을 자세히 보고, Claude Code의 `/security-review`로 보안 리뷰를 한 번 더 한다'),
    (100, '🔴 `risk:critical`', '사람이 근거가 된 설계 기록(ADR·spec 문서)을 PR 본문에 링크하고, 그 기록과 맞춰 보며 전부 본다'),
)
MARKER = '<!-- risk-score -->'
PLACEHOLDER = f'''{MARKER}
### Risk score: 평가 중

<sub>diff만 보고 평가하는 중이다. 끝나면 이 댓글에 점수가 적힌다.</sub>
'''


def gh(*args, data=None):
    result = subprocess.run(['gh', *args], input=data, capture_output=True, text=True)
    if result.returncode != 0:
        sys.exit(f'gh {" ".join(args[:2])} 실패: {result.stderr.strip()}')
    return result.stdout


def validate(result, head):
    if not isinstance(result, dict) or not isinstance(result.get('axes'), dict):
        sys.exit('평가 결과를 쓰지 않는다.\n- JSON 최상위와 axes는 객체여야 한다')
    errors = []
    if result.get('commit') != head:
        errors.append(f'평가한 커밋이 PR head가 아니다. 다시 평가한다: {result.get("commit")} != {head}')
    if not str(result.get('summary') or '').strip():
        errors.append('요약이 비었다')
    axes = result.get('axes') or {}
    if set(axes) != {key for key, _, _ in AXES}:
        errors.append(f'축이 맞지 않는다: {sorted(axes)}')
    for key, _, cap in AXES:
        score = axes.get(key)
        if type(score) is not int or not 0 <= score <= cap:
            errors.append(f'{key} 점수가 0~{cap} 정수가 아니다: {score!r}')
    if errors:
        sys.exit('평가 결과를 쓰지 않는다.\n- ' + '\n- '.join(errors))


def line(text):
    """한 줄로 펴고 `~`를 이스케이프한다. `~`가 두 개면 GitHub가 그 사이를 취소선으로 그린다."""
    return re.sub(r'\s*\n\s*', ' ', str(text).strip()).replace('~', '\\~')


def render(result):
    axes = result['axes']
    total = sum(axes[key] for key, _, _ in AXES)
    level, todo = next((name, todo) for limit, name, todo in LEVELS if total <= limit)
    commit = result['commit']
    rows = '\n'.join(f'| {name} | {axes[key]} | {cap} |' for key, name, cap in AXES)
    return f'''{MARKER}
<!-- risk-score-commit: {commit} -->
### Risk score: {total} / 100 — {level}

| 축 | 점수 | 만점 |
| :--- | ---: | ---: |
{rows}

> 할 일: {todo}

#### 요약

{line(result['summary'])}

<sub>평가한 커밋 `{commit[:7]}` · 기준 `docs/conventions/review.md`의 "risk score" · PR 본문·댓글 없이 diff만 보고 매겼다</sub>
'''


def write_comment(repo, pr, body, only_if_missing=False, commit=None):
    me = gh('api', 'user', '-q', '.login').strip()
    comments = json.loads(gh('api', f'repos/{repo}/issues/{pr}/comments', '--paginate', '--slurp'))
    mine = [c for page in comments for c in page if c['user']['login'] == me and MARKER in c['body']]
    if mine and only_if_missing:
        return mine[-1]['html_url']
    payload = json.dumps({'body': body}, ensure_ascii=False)
    if commit:
        # 조회하는 사이 push되거나 PR이 닫혔으면 쓰지 않는다. 이 확인과 쓰기 사이의 짧은 틈은 남는다
        latest = json.loads(gh('pr', 'view', pr, '--json', 'state,headRefOid'))
        if latest['state'] != 'OPEN':
            sys.exit(f'평가 결과를 쓰지 않는다.\n- 그사이 PR #{pr}이 닫혔다')
        if latest['headRefOid'] != commit:
            sys.exit(f'평가 결과를 쓰지 않는다.\n- 그사이 PR head가 바뀌었다. 다시 평가한다: {commit} != {latest["headRefOid"]}')
    if mine:
        return json.loads(gh('api', '-X', 'PATCH', f'repos/{repo}/issues/comments/{mine[-1]["id"]}', '--input', '-', data=payload))['html_url']
    return json.loads(gh('api', '-X', 'POST', f'repos/{repo}/issues/{pr}/comments', '--input', '-', data=payload))['html_url']


def main():
    flags = {a for a in sys.argv[1:] if a.startswith('--')}
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    placeholder = '--placeholder' in flags
    if len(args) != (1 if placeholder else 2) or not flags <= {'--placeholder', '--dry-run'}:
        sys.exit(__doc__)
    pr = args[0]
    pr_info = json.loads(gh('pr', 'view', pr, '--json', 'state,headRefOid'))
    if pr_info['state'] != 'OPEN':
        sys.exit(f'PR #{pr}이 열려 있지 않다')
    repo = gh('repo', 'view', '--json', 'nameWithOwner', '-q', '.nameWithOwner').strip()
    if placeholder:
        print(write_comment(repo, pr, PLACEHOLDER, only_if_missing=True))
        return

    with open(args[1]) as f:
        result = json.load(f)
    validate(result, pr_info['headRefOid'])
    body = render(result)
    if '--dry-run' in flags:
        print(body)
        return
    print(write_comment(repo, pr, body, commit=result['commit']))


if __name__ == '__main__':
    main()
