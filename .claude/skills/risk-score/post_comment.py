"""risk-score skill의 평가 결과(JSON)를 확인하고 PR의 risk score 댓글로 쓴 뒤 단계 라벨을 붙인다. 댓글이 이미 있으면 고친다.

    python3 post_comment.py <PR 번호> <평가 JSON 파일> [--dry-run]

축 이름·최대 점수·단계 구간·라벨 이름은 docs/conventions/review.md의 "risk score"와 같아야 한다.
"""
import json
import re
import subprocess
import sys
from urllib.parse import quote

import scope

AXES = (  # (키, 표에 쓸 이름, 최대 점수). 이름은 review.md의 점수 기준 제목과 같다
    ('security', '🔐 보안·위험영역', 30),
    ('scope', '📏 변경 규모', 20),
    ('breaking', '💥 호환성 깨짐', 20),
    ('tests', '✅ 테스트 부족', 15),
    ('migration', '🗃️ DB·배포 변경', 15),
)
LEVELS = (  # (점수 상한, 동그라미, 라벨, 할 일). 동그라미 색은 review.md의 단계 표와 같다
    (15, '🟢', 'risk:low', 'Codex 리뷰만 본다'),
    (35, '🟡', 'risk:medium', '사람이 diff를 한 번 훑는다'),
    (60, '🟠', 'risk:high', '사람이 요약에 적힌 위험한 부분을 자세히 보고, Claude Code의 `/security-review`로 보안 리뷰를 한 번 더 한다'),
    (100, '🔴', 'risk:critical', '사람이 근거가 된 설계 기록(ADR·구현 spec·내부 spec)을 PR 본문에 링크하고, 그 기록과 맞춰 보며 전부 본다'),
)
MARKER = '<!-- risk-score -->'


def gh(*args, data=None, check=True):
    result = subprocess.run(['gh', *args], input=data, capture_output=True, text=True)
    if not check:
        return result
    if result.returncode != 0:
        sys.exit(f'gh {" ".join(args[:2])} 실패: {result.stderr.strip()}')
    return result.stdout


def level_of(result):
    total = sum(result['axes'][key] for key, _, _ in AXES)
    return total, next(level for level in LEVELS if total <= level[0])


def validate(result, head):
    if not isinstance(result, dict) or not isinstance(result.get('axes'), dict):
        sys.exit('평가 결과를 쓰지 않는다.\n- JSON 최상위와 axes는 객체여야 한다')
    errors = []
    if result.get('commit') != head:
        errors.append(f'평가한 커밋이 PR head가 아니다. 다시 평가한다: {result.get("commit")} != {head}')
    summary = result.get('summary')
    if not isinstance(summary, list) or not summary or not all(isinstance(s, str) and s.strip() for s in summary):
        errors.append(f'요약이 빈 줄 없는 문자열 목록이 아니다: {summary!r}')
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


def render(result, scope_lines):
    axes = result['axes']
    total, (_, dot, label, todo) = level_of(result)
    commit = result['commit']
    rows = '\n'.join(f'| {name} | {axes[key]} | {cap} |' for key, name, cap in AXES)
    bullets = '\n'.join(f'- {line(s)}' for s in result['summary'])
    counted, skipped = scope_lines
    return f'''{MARKER}
<!-- risk-score-commit: {commit} -->
### Risk score: {total} / 100 — {dot} `{label}`

| 축 | 점수 | 만점 |
| :--- | ---: | ---: |
{rows}

변경 규모로 센 것: {counted}<br>
세지 않은 것: {skipped}

> 할 일: {todo}

#### 요약

{bullets}

<sub>평가한 커밋 `{commit[:7]}` · 기준 `docs/conventions/review.md`의 "risk score" · PR 본문·댓글 없이 diff만 보고 매겼다</sub>
'''


def write_comment(repo, pr, body, commit):
    me = gh('api', 'user', '-q', '.login').strip()
    comments = json.loads(gh('api', f'repos/{repo}/issues/{pr}/comments', '--paginate', '--slurp'))
    mine = [c for page in comments for c in page if c['user']['login'] == me and MARKER in c['body']]
    payload = json.dumps({'body': body}, ensure_ascii=False)
    # 조회하는 사이 push되거나 PR이 닫혔으면 쓰지 않는다. 이 확인과 쓰기 사이의 짧은 틈은 남는다
    latest = json.loads(gh('pr', 'view', pr, '--json', 'state,headRefOid'))
    if latest['state'] != 'OPEN':
        sys.exit(f'평가 결과를 쓰지 않는다.\n- 그사이 PR #{pr}이 닫혔다')
    if latest['headRefOid'] != commit:
        sys.exit(f'평가 결과를 쓰지 않는다.\n- 그사이 PR head가 바뀌었다. 다시 평가한다: {commit} != {latest["headRefOid"]}')
    if mine:
        return json.loads(gh('api', '-X', 'PATCH', f'repos/{repo}/issues/comments/{mine[-1]["id"]}', '--input', '-', data=payload))['html_url']
    return json.loads(gh('api', '-X', 'POST', f'repos/{repo}/issues/{pr}/comments', '--input', '-', data=payload))['html_url']


def set_label(repo, pr, label, commit):
    """risk 라벨을 label 하나만 남긴다. 중간에 실패해도 risk 라벨이 없어지지 않게 새 라벨을 먼저 붙인다.
    저장소에 없는 라벨을 붙이면 GitHub가 색 없이 새로 만들어 버리므로 먼저 확인한다."""
    found = gh('api', f'repos/{repo}/labels/{quote(label, safe="")}', check=False)
    if found.returncode != 0:
        if '(HTTP 404)' in found.stderr:
            sys.exit(f'저장소에 {label} 라벨이 없어 붙이지 않았다. 댓글은 썼다')
        sys.exit(f'{label} 라벨을 확인하지 못해 붙이지 않았다. 댓글은 썼다: {found.stderr.strip()}')
    # 평가하는 사이 손으로 붙인 risk 라벨도 지우도록 바꾸기 직전에 다시 읽는다
    latest = json.loads(gh('pr', 'view', pr, '--json', 'headRefOid,labels'))
    if latest['headRefOid'] != commit:
        sys.exit(f'그사이 PR head가 바뀌었다. 다시 평가한다. 댓글은 옛 커밋 점수로 썼고 라벨은 바꾸지 않았다: {commit} != {latest["headRefOid"]}')
    current = [l['name'] for l in latest['labels']]
    if label not in current:
        gh('api', '-X', 'POST', f'repos/{repo}/issues/{pr}/labels', '--input', '-',
           data=json.dumps({'labels': [label]}))
    for old in current:
        if old.startswith('risk:') and old != label:
            gh('api', '-X', 'DELETE', f'repos/{repo}/issues/{pr}/labels/{quote(old, safe="")}')


def main():
    args = [a for a in sys.argv[1:] if a != '--dry-run']
    if len(args) != 2:
        sys.exit(__doc__)
    pr, path = args
    pr_info = json.loads(gh('pr', 'view', pr, '--json', 'state,headRefOid,baseRefName'))
    if pr_info['state'] != 'OPEN':
        sys.exit(f'PR #{pr}이 열려 있지 않다')
    with open(path) as f:
        result = json.load(f)
    validate(result, pr_info['headRefOid'])
    try:
        kinds = scope.count(f'origin/{pr_info["baseRefName"]}', result['commit'])
    except subprocess.CalledProcessError as e:
        sys.exit(f'변경 규모를 세지 못했다: {e.stderr.strip()}')
    floor = scope.table_score(kinds)
    if result['axes']['scope'] < floor:
        total = kinds['total']
        sys.exit(f'평가 결과를 쓰지 않는다.\n- scope 점수가 scope.py가 센 합계({total["files"]}파일 {total["lines"]:,}줄)의 '
                 f'표 점수 {floor}보다 낮다: {result["axes"]["scope"]}')
    body = render(result, scope.describe(kinds))
    if '--dry-run' in sys.argv:
        print(body)
        return

    repo = gh('repo', 'view', '--json', 'nameWithOwner', '-q', '.nameWithOwner').strip()
    print(write_comment(repo, pr, body, result['commit']))
    set_label(repo, pr, level_of(result)[1][2], result['commit'])


if __name__ == '__main__':
    main()
