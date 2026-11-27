"""risk-score skill의 평가 결과(JSON)를 확인하고 PR의 risk score 댓글로 쓴다. 댓글이 이미 있으면 고친다.

    python3 post_comment.py <PR 번호> <평가 JSON 파일> [--dry-run]

축 이름·최대 점수·단계 구간은 docs/conventions/review.md의 "risk score"와 같아야 한다.
"""
import json
import re
import subprocess
import sys

AXES = (  # (키, 표에 쓸 이름, 최대 점수)
    ('security', '보안·위험영역', 30),
    ('scope', '스코프', 20),
    ('breaking', 'Breaking change', 20),
    ('tests', '테스트', 15),
    ('migration', '마이그레이션', 15),
)
LEVELS = ((15, 'low'), (35, 'medium'), (60, 'high'), (100, 'critical'))
MARKER = '<!-- risk-score -->'


def gh(*args, data=None):
    result = subprocess.run(['gh', *args], input=data, capture_output=True, text=True)
    if result.returncode != 0:
        sys.exit(f'gh {" ".join(args[:2])} 실패: {result.stderr.strip()}')
    return result.stdout


def validate(result, head):
    errors = []
    if result.get('commit') != head:
        errors.append(f'평가한 커밋이 PR head가 아니다. 다시 평가한다: {result.get("commit")} != {head}')
    axes = result.get('axes') or {}
    if set(axes) != {key for key, _, _ in AXES}:
        errors.append(f'축이 맞지 않는다: {sorted(axes)}')
    for key, _, cap in AXES:
        axis = axes.get(key) or {}
        score = axis.get('score')
        if type(score) is not int or not 0 <= score <= cap:
            errors.append(f'{key} 점수가 0~{cap} 정수가 아니다: {score!r}')
        if not str(axis.get('reason') or '').strip():
            errors.append(f'{key} 근거가 비었다')
    if errors:
        sys.exit('평가 결과를 쓰지 않는다.\n- ' + '\n- '.join(errors))


def cell(text):
    return re.sub(r'\s*\n\s*', ' ', text.strip()).replace('|', '\\|')


def render(result):
    axes = result['axes']
    total = sum(axes[key]['score'] for key, _, _ in AXES)
    level = next(name for limit, name in LEVELS if total <= limit)
    commit = result['commit']
    rows = '\n'.join(f'| {name} | {axes[key]["score"]} / {cap} | {cell(axes[key]["reason"])} |' for key, name, cap in AXES)
    return f'''{MARKER}
<!-- risk-score-commit: {commit} -->
## Risk score: {total} / 100 · {level}

평가한 커밋 `{commit[:7]}`. 기준은 `docs/conventions/review.md`의 "risk score"이고, PR 본문·댓글을 보지 않고 diff만으로 매겼다.

| 축 | 점수 | 근거 |
| --- | --- | --- |
{rows}
'''


def main():
    args = [a for a in sys.argv[1:] if a != '--dry-run']
    if len(args) != 2:
        sys.exit(__doc__)
    pr, path = args
    with open(path) as f:
        result = json.load(f)
    pr_info = json.loads(gh('pr', 'view', pr, '--json', 'state,headRefOid'))
    if pr_info['state'] != 'OPEN':
        sys.exit(f'PR #{pr}이 열려 있지 않다')
    validate(result, pr_info['headRefOid'])
    body = render(result)
    if '--dry-run' in sys.argv:
        print(body)
        return

    repo = gh('repo', 'view', '--json', 'nameWithOwner', '-q', '.nameWithOwner').strip()
    me = gh('api', 'user', '-q', '.login').strip()
    comments = json.loads(gh('api', f'repos/{repo}/issues/{pr}/comments', '--paginate', '--slurp'))
    mine = [c for page in comments for c in page if c['user']['login'] == me and MARKER in c['body']]
    payload = json.dumps({'body': body}, ensure_ascii=False)
    if mine:
        url = json.loads(gh('api', '-X', 'PATCH', f'repos/{repo}/issues/comments/{mine[-1]["id"]}', '--input', '-', data=payload))['html_url']
    else:
        url = json.loads(gh('api', '-X', 'POST', f'repos/{repo}/issues/{pr}/comments', '--input', '-', data=payload))['html_url']
    print(url)


if __name__ == '__main__':
    main()
