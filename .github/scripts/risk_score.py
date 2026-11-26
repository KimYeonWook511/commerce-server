"""PR의 risk score를 계산해 PR 댓글·라벨·상태 체크(risk-gate)로 남긴다.

점수 기준과 단계는 docs/conventions/review.md의 "risk score"에 있다. 기준을 바꾸면 이 파일과 그 문서를 함께 고친다.

CI에서: GITHUB_TOKEN, GITHUB_REPOSITORY, PR_NUMBER, EVENT_ACTION을 받아 돈다.
로컬에서 점수만 보려면: python3 .github/scripts/risk_score.py --dry-run <PR 번호>
  (gh CLI 로그인 토큰을 쓴다. 댓글·라벨·상태는 바꾸지 않는다.)

PR 코드를 체크아웃하거나 실행하지 않는다. 바뀐 파일과 diff는 GitHub API로만 읽는다.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = 'https://api.github.com'
CODEX_LOGIN = 'chatgpt-codex-connector[bot]'
COMMENT_MARKER = '<!-- risk-score -->'
STATUS_CONTEXT = 'risk-gate'
ACCEPTED_LABEL = 'risk-accepted'
LEVELS = [  # (상한 점수, 단계)
    (15, 'low'),
    (35, 'medium'),
    (60, 'high'),
    (100, 'critical'),
]
LEVEL_ORDER = ['low', 'medium', 'high', 'critical']
LABEL_COLORS = {'low': '0e8a16', 'medium': 'fbca04', 'high': 'd93f0b', 'critical': 'b60205'}
ACCEPTED_COLOR = '1d76db'

MAIN = 'src/main/java/com/commerce/'
TEST = 'src/test/'
MIGRATION = re.compile(r'^src/main/resources/db/migration/V[^/]+\.sql$')
CONFIG = re.compile(r'^(src/main/resources/application[^/]*\.ya?ml|\.env[^/]*\.example)$')
PROD_DEPLOY = re.compile(r'^(src/main/resources/application-prod\.ya?ml|docker-compose(?!\.local)[^/]*\.ya?ml|\.github/workflows/cd\.yml)$')


# --- GitHub API ---------------------------------------------------------------------------------

def token():
    if os.environ.get('GITHUB_TOKEN'):
        return os.environ['GITHUB_TOKEN']
    return subprocess.run(['gh', 'auth', 'token'], capture_output=True, text=True, check=True).stdout.strip()


def request(method, path, body=None):
    url = path if path.startswith('http') else f'{API}{path}'
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={
        'Authorization': f'Bearer {token()}',
        'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28',
    })
    with urllib.request.urlopen(req) as res:
        text = res.read().decode()
        return json.loads(text) if text else None


def paged(path):
    items, page = [], 1
    while True:
        sep = '&' if '?' in path else '?'
        batch = request('GET', f'{path}{sep}per_page=100&page={page}')
        items += batch
        if len(batch) < 100:
            return items
        page += 1


def graphql(query, **variables):
    return request('POST', '/graphql', {'query': query, 'variables': variables})['data']


# --- 점수 -----------------------------------------------------------------------------------------

def added_lines(f):
    return [line[1:] for line in (f.get('patch') or '').splitlines()
            if line.startswith('+') and not line.startswith('+++')]


def changed_lines(f):
    return [line[1:] for line in (f.get('patch') or '').splitlines()
            if line[:1] in '+-' and not line.startswith(('+++', '---'))]


def domain_of(path):
    if not path.startswith(MAIN):
        return None
    name = path[len(MAIN):].split('/')[0]
    return None if name in ('common', 'CommerceBackendApplication.java') else name


class Axis:
    def __init__(self, name, cap):
        self.name, self.cap, self.reasons = name, cap, []

    def add(self, points, reason):
        self.reasons.append((points, reason))

    @property
    def score(self):
        return min(self.cap, sum(p for p, _ in self.reasons))


def first(files, predicate):
    return next((f['filename'] for f in files if predicate(f)), None)


def score(files):
    security = Axis('보안·위험영역', 30)
    scope = Axis('스코프', 20)
    breaking = Axis('Breaking change', 20)
    tests = Axis('테스트', 15)
    migration = Axis('마이그레이션', 15)

    main = [f for f in files if f['filename'].startswith('src/main/')]

    # 1축. 보안·위험영역 (docs/conventions/spec-constitution.md의 위험영역 포함)
    hit = first(main, lambda f: f['filename'].startswith((f'{MAIN}auth/', f'{MAIN}common/security/')))
    if hit:
        security.add(15, f'인증·인가 (`{hit}`)')
    hit = first(main, lambda f: f['filename'].startswith(f'{MAIN}payment/')
                or (f['filename'].startswith(f'{MAIN}order/') and re.search(r'(Cancel|Refund|Price|Amount)', f['filename'])))
    if hit:
        security.add(15, f'결제·환불·금액 (`{hit}`)')
    hit = first(main, lambda f: re.match(rf'{MAIN}[^/]+/domain/(?!exception/)', f['filename'])
                or f['filename'].startswith((f'{MAIN}stock/application/', f'{MAIN}order/application/service/')))
    if hit:
        security.add(10, f'데이터 모델·상태 전이 (`{hit}`)')
    hit = first(files, lambda f: re.match(r'^\.env[^/]*\.example$', f['filename'])
                or (CONFIG.match(f['filename']) and any(re.search(r'(secret|password|key|token)', l, re.I) for l in changed_lines(f))))
    if hit:
        security.add(10, f'비밀 값·암호화 설정 (`{hit}`)')
    hit = first(main, lambda f: '/presentation/' in f['filename']
                and (f['status'] == 'added' or any(re.search(r'@(Get|Post|Put|Patch|Delete|Request)Mapping', l) for l in added_lines(f))))
    if hit:
        security.add(5, f'새 외부 입력 경로 (`{hit}`)')
    hit = first(files, lambda f: f['filename'] == 'build.gradle'
                and any(re.search(r'\b(implementation|runtimeOnly|compileOnly|annotationProcessor|api)\b', l) for l in changed_lines(f)))
    if hit:
        security.add(5, '의존성 변경 (`build.gradle`)')

    # 2축. 스코프
    count = len(files)
    lines = sum(f['additions'] + f['deletions'] for f in files)
    for limit, points in ((5, 0), (10, 3), (20, 6), (30, 8)):
        if count <= limit:
            break
    else:
        points = 10
    scope.add(points, f'바뀐 파일 {count}개')
    for limit, points in ((100, 0), (300, 3), (800, 6), (2000, 8)):
        if lines <= limit:
            break
    else:
        points = 10
    scope.add(points, f'바뀐 줄 {lines:,}줄')
    domains = sorted({d for d in (domain_of(f['filename']) for f in files) if d})
    if len(domains) > 1:
        scope.add(2 * (len(domains) - 1), f'여러 도메인에 걸침 ({", ".join(domains)})')

    # 3축. Breaking change
    hit = first(files, lambda f: f['filename'] == 'docs/api-spec.md'
                or ('/presentation/' in f['filename'] and f['filename'].startswith(MAIN)))
    if hit:
        breaking.add(8, f'API 계약 (`{hit}`)')
    added_migrations = [f for f in files if MIGRATION.match(f['filename']) and f['status'] == 'added']
    if added_migrations:
        breaking.add(6, f'DB 스키마 (`{added_migrations[0]["filename"]}`)')
    hit = first(files, lambda f: CONFIG.match(f['filename'])
                and any(re.match(r'^\s*[A-Za-z0-9_.-]+\s*[:=]', l) for l in changed_lines(f)))
    if hit:
        breaking.add(4, f'환경 변수·설정 키 (`{hit}`)')
    hit = first(main, lambda f: any('@Deprecated' in l for l in added_lines(f)))
    if hit:
        breaking.add(2, f'`@Deprecated` 추가 (`{hit}`)')

    # 4축. 테스트
    main_lines = sum(f['additions'] + f['deletions'] for f in main)
    test_files = [f for f in files if f['filename'].startswith(TEST)]
    test_lines = sum(f['additions'] + f['deletions'] for f in test_files)
    if main and not test_files:
        tests.add(10, '운영 코드가 바뀌었는데 테스트 변경이 없음')
    deleted = [f['filename'] for f in test_files if f['status'] == 'removed']
    if deleted:
        tests.add(5, f'테스트 파일 삭제 (`{deleted[0]}`)')
    if main and test_files and test_lines < 0.3 * main_lines:
        tests.add(5, f'테스트 변경 {test_lines:,}줄이 운영 코드 변경 {main_lines:,}줄의 30% 미만')

    # 5축. 마이그레이션
    if added_migrations:
        migration.add(8, f'Flyway 마이그레이션 추가 {len(added_migrations)}개')
        body = [l for f in added_migrations for l in added_lines(f)]
        if any(re.match(r'^\s*(UPDATE|DELETE|INSERT)\b', l, re.I) for l in body):
            migration.add(5, '기존 데이터를 고치는 문장 (UPDATE·DELETE·INSERT)')
        # 테이블·컬럼 삭제만 센다. MySQL은 `ALTER TABLE t DROP c`처럼 COLUMN을 빼고 쓸 수 있다
        drop = r'\bDROP\s+(?!(INDEX|KEY|FOREIGN|PRIMARY|CONSTRAINT|CHECK|PARTITION|TRIGGER|VIEW|PROCEDURE|FUNCTION|EVENT)\b)\w+'
        if any(re.search(drop, l, re.I) for l in body):
            migration.add(7, '컬럼·테이블 삭제 (DROP)')
    hit = first(files, lambda f: PROD_DEPLOY.match(f['filename']))
    if hit:
        migration.add(5, f'운영 배포 설정 (`{hit}`)')

    return [security, scope, breaking, tests, migration]


def level_of(total):
    return next(name for limit, name in LEVELS if total <= limit)


def raise_to(level, minimum):
    return max(level, minimum, key=LEVEL_ORDER.index)


# --- Codex 리뷰 ----------------------------------------------------------------------------------

def codex_state(repo, number, head_sha):
    """Codex 요약 댓글의 상태와 해결 안 된 P0·P1 지적 수."""
    reviewed = False
    for c in paged(f'/repos/{repo}/issues/{number}/comments'):
        if c['user']['login'] != CODEX_LOGIN:
            continue
        m = re.search(r'codex-review-state:v1 (\{.*?\}) -->', c['body'])
        if m:
            review = json.loads(m.group(1)).get('code_review') or {}
            reviewed = review.get('commit_sha') == head_sha and review.get('status') == 'completed'
    owner, name = repo.split('/')
    threads, cursor = [], None
    while True:
        data = graphql('''query($owner:String!,$name:String!,$number:Int!,$cursor:String){repository(owner:$owner,name:$name){
          pullRequest(number:$number){reviewThreads(first:100,after:$cursor){pageInfo{hasNextPage endCursor}
          nodes{isResolved comments(first:1){nodes{author{login} body}}}}}}}''',
                       owner=owner, name=name, number=number, cursor=cursor)
        page = data['repository']['pullRequest']['reviewThreads']
        threads += page['nodes']
        if not page['pageInfo']['hasNextPage']:
            break
        cursor = page['pageInfo']['endCursor']
    p0 = p1 = 0
    for thread in threads:
        comment = (thread['comments']['nodes'] or [{}])[0]
        if thread['isResolved'] or (comment.get('author') or {}).get('login') != CODEX_LOGIN.removesuffix('[bot]'):
            continue
        body = comment.get('body', '')
        p0 += 'P0 Badge' in body
        p1 += 'P1 Badge' in body
    return reviewed, p0, p1


# --- pre-PR 리뷰 기록 -----------------------------------------------------------------------------
# .claude/hooks/require-pre-pr-review.py도 이 함수로 PR 본문을 읽는다.

PRE_PR_SECTION = re.compile(r'^## pre-PR 리뷰[ \t]*$(.*?)(?=^## |\Z)', re.M | re.S)
REVIEWED_COMMIT = re.compile(r'리뷰한 커밋:[ \t]*`?([0-9a-f]{7,40})\b')


def pre_pr_record(body):
    """PR 본문의 "## pre-PR 리뷰" 절에서 리뷰한 커밋을 꺼낸다. (커밋, 없을 때의 이유)."""
    section = PRE_PR_SECTION.search(re.sub(r'<!--.*?-->', '', body or '', flags=re.S))
    if not section:
        return None, 'PR 본문에 `## pre-PR 리뷰` 절이 없다'
    commit = REVIEWED_COMMIT.search(section.group(1))
    if not commit:
        return None, '`리뷰한 커밋:`에 커밋 해시가 없다'
    return commit.group(1), None


def pre_pr_check(repo, number, body):
    """(통과 여부, 설명). 리뷰한 커밋이 이 PR의 커밋이어야 통과한다."""
    sha, reason = pre_pr_record(body)
    if not sha:
        return False, reason
    if not any(c['sha'].startswith(sha) for c in paged(f'/repos/{repo}/pulls/{number}/commits')):
        return False, f'리뷰한 커밋 `{sha[:7]}`이 이 PR의 커밋이 아니다'
    return True, f'커밋 `{sha[:7]}`에서 리뷰했다'


# --- 판정과 출력 -----------------------------------------------------------------------------------

def decide(level, accepted, adr_linked, reviewed, pre_pr_ok):
    """risk-gate 상태와 설명."""
    if not pre_pr_ok:
        return 'failure', 'pre-PR 리뷰 기록이 없거나 맞지 않다'
    if not reviewed and not accepted:
        return 'pending', 'Codex 리뷰가 이 커밋을 아직 보지 않았다'
    if level == 'low':
        return 'success', 'low: 머지를 막지 않는다'
    if level == 'critical':
        if accepted and adr_linked:
            return 'success', 'critical: 확인 라벨과 ADR 링크가 있다'
        return 'failure', f'critical: `{ACCEPTED_LABEL}` 라벨과 PR 본문의 ADR 링크가 필요하다'
    if accepted:
        return 'success', f'{level}: 확인 라벨이 있다'
    return 'failure', f'{level}: `{ACCEPTED_LABEL}` 라벨이 필요하다'


ACTIONS = {
    'low': 'Codex 리뷰만으로 머지를 막지 않는다.',
    'medium': f'사람이 diff를 확인한 뒤 `{ACCEPTED_LABEL}` 라벨을 단다.',
    'high': f'PR에 `@codex security review` 댓글로 Codex 보안 리뷰를 요청하고, 확인한 뒤 `{ACCEPTED_LABEL}` 라벨을 단다.',
    'critical': f'PR 본문에 근거 ADR(`docs/adr/`) 링크를 적고, 확인한 뒤 `{ACCEPTED_LABEL}` 라벨을 단다.',
}


def render(axes, total, base_level, level, p0, p1, reviewed, pre_pr, state, description, accepted_removed, accepted_sha):
    rows = '\n'.join(
        f'| {a.name} | {a.score} / {a.cap} | ' + ('<br>'.join(f'+{p} {r}' for p, r in a.reasons if p) or '-') + ' |'
        for a in axes)
    bump = ''
    if level != base_level:
        bump = f'\n\nCodex의 해결 안 된 지적(P0 {p0}건, P1 {p1}건) 때문에 점수 단계 `{base_level}`에서 `{level}`로 올렸다.'
    note = ''
    if accepted_removed:
        note = f'\n\n이 커밋은 `{ACCEPTED_LABEL}` 라벨을 단 때의 커밋이 아니라 라벨을 뗐다. diff를 확인한 뒤 다시 단다.'
    review_line = '이 커밋의 Codex 리뷰가 끝났다' if reviewed else 'Codex 리뷰가 이 커밋을 아직 보지 않았다'
    pre_pr_ok, pre_pr_text = pre_pr
    if not pre_pr_ok:
        pre_pr_text += '. 이 저장소의 `pre-pr-review` skill로 리뷰하고 PR 본문의 `## pre-PR 리뷰` 절을 채운다'
    accepted_marker = f'\n<!-- risk-accepted-sha:{accepted_sha} -->' if accepted_sha else ''
    return f'''{COMMENT_MARKER}{accepted_marker}
## Risk score: {total} / 100 · `risk:{level}`

| 축 | 점수 | 근거 |
|---|---|---|
{rows}{bump}

- **risk-gate**: {state} — {description}
- **pre-PR 리뷰**: {pre_pr_text}
- **Codex**: {review_line}. 해결 안 된 지적 P0 {p0}건, P1 {p1}건
- **할 일**: {ACTIONS[level]}{note}

<sub>기준: `docs/conventions/review.md`의 "risk score". 계산: `.github/scripts/risk_score.py`</sub>'''


def remove_label(repo, number, label):
    try:
        request('DELETE', f'/repos/{repo}/issues/{number}/labels/{urllib.parse.quote(label)}')
    except urllib.error.HTTPError as e:
        if e.code != 404:  # 그사이 누가 먼저 뗐다
            raise


def ensure_label(repo, name, color):
    try:
        request('POST', f'/repos/{repo}/labels', {'name': name, 'color': color})
    except urllib.error.HTTPError:
        pass  # 이미 있다


def apply_labels(repo, number, current, level):
    # risk-accepted는 사람이 PR에 단다. 화면에서 고를 수 있게 저장소에 만들어만 둔다
    ensure_label(repo, ACCEPTED_LABEL, ACCEPTED_COLOR)
    for name in LEVEL_ORDER:
        label = f'risk:{name}'
        ensure_label(repo, label, LABEL_COLORS[name])
        if name != level and label in current:
            remove_label(repo, number, label)
    if f'risk:{level}' not in current:
        request('POST', f'/repos/{repo}/issues/{number}/labels', {'labels': [f'risk:{level}']})


def find_comment(repo, number):
    for c in paged(f'/repos/{repo}/issues/{number}/comments'):
        if COMMENT_MARKER in c['body'] and c['user']['type'] == 'Bot':
            return c
    return None


def upsert_comment(repo, number, existing, body):
    if existing:
        request('PATCH', existing['url'], {'body': body})
    else:
        request('POST', f'/repos/{repo}/issues/{number}/comments', {'body': body})


def adr_linked(repo, body, head):
    """PR 본문이 PR head에 실제로 있는 ADR 파일을 가리키나."""
    for path in set(re.findall(r'docs/adr/[^\s)`\]]+\.md', body or '')):
        try:
            request('GET', f'/repos/{repo}/contents/{urllib.parse.quote(path)}?ref={head}')
            return True
        except urllib.error.HTTPError:
            continue
    return False


# Codex 리뷰가 끝나도 pull_request_target 이벤트는 생기지 않는다. 그래서 Codex가 그 커밋을 아직 안 봤으면,
# 어느 이벤트로 돌았든 리뷰가 끝날 때까지 기다렸다가 다시 계산한다. 기다리던 작업이 다음 이벤트에 취소되면 새로 시작한 작업이 다시 기다린다.
WAIT_SECONDS = 20 * 60
POLL_SECONDS = 30


def evaluate(repo, number, dry_run, action, event_label):
    """한 번 계산해 남긴다. Codex 리뷰를 더 기다릴 필요가 없는지와 head 커밋을 돌려준다.

    pre-PR 리뷰 기록이 없으면 Codex 리뷰와 상관없이 실패이므로 기다리지 않는다. 기록을 채우면 PR 본문 수정으로 다시 돈다.
    risk-accepted 라벨이 인정되면 판정이 Codex 리뷰를 기다리지 않으므로 역시 기다리지 않는다.
    """
    pr = request('GET', f'/repos/{repo}/pulls/{number}')
    head = pr['head']['sha']
    files = paged(f'/repos/{repo}/pulls/{number}/files')
    axes = score(files)
    total = sum(a.score for a in axes)
    base_level = level_of(total)
    reviewed, p0, p1 = codex_state(repo, number, head)
    level = base_level
    if p1:
        level = raise_to(level, 'high')
    if p0:
        level = raise_to(level, 'critical')

    # risk-accepted는 그 라벨을 단 때의 커밋에만 쓴다. 그 커밋을 댓글에 기록하고, 다음 경우에는 뗀다.
    # - 새 커밋이 push됐다(synchronize), 또는 기록된 커밋이 지금 head가 아니다
    # - 기록이 없는데 이번 이벤트가 그 라벨을 단 것이 아니다. 라벨을 단 작업이 기록 전에 취소된 경우다
    existing = find_comment(repo, number)
    recorded = re.search(r'risk-accepted-sha:(\w+)', existing['body']) if existing else None
    just_accepted = action == 'labeled' and event_label == ACCEPTED_LABEL
    labels = {l['name'] for l in pr['labels']}
    accepted_sha = None
    accepted_removed = False
    if ACCEPTED_LABEL in labels:
        stale = (action == 'synchronize'
                 or (recorded and recorded.group(1) != head)
                 or (not recorded and not just_accepted))
        if stale:
            accepted_removed = True
            labels.discard(ACCEPTED_LABEL)
        else:
            accepted_sha = recorded.group(1) if recorded else head
    linked = adr_linked(repo, pr.get('body'), head)
    pre_pr = pre_pr_check(repo, number, pr.get('body'))
    state, description = decide(level, ACCEPTED_LABEL in labels, linked, reviewed, pre_pr[0])
    body = render(axes, total, base_level, level, p0, p1, reviewed, pre_pr, state, description, accepted_removed, accepted_sha)

    if dry_run:
        print(body)
        return reviewed or ACCEPTED_LABEL in labels or not pre_pr[0], head
    if accepted_removed:
        remove_label(repo, number, ACCEPTED_LABEL)
    apply_labels(repo, number, labels, level)
    upsert_comment(repo, number, existing, body)
    request('POST', f'/repos/{repo}/statuses/{head}', {
        'state': state, 'context': STATUS_CONTEXT, 'description': description[:140],
        'target_url': pr['html_url']})
    print(f'risk score {total}, level {level}, risk-gate {state}')
    return reviewed or ACCEPTED_LABEL in labels or not pre_pr[0], head


def main():
    dry_run = '--dry-run' in sys.argv
    args = [a for a in sys.argv[1:] if a != '--dry-run']
    repo = os.environ.get('GITHUB_REPOSITORY') or subprocess.run(
        ['gh', 'repo', 'view', '--json', 'nameWithOwner', '-q', '.nameWithOwner'],
        capture_output=True, text=True, check=True).stdout.strip()
    number = int(args[0] if args else os.environ['PR_NUMBER'])
    action = os.environ.get('EVENT_ACTION', '')
    event_label = os.environ.get('EVENT_LABEL', '')

    pr = request('GET', f'/repos/{repo}/pulls/{number}')
    if pr['base']['ref'] != 'develop':
        print('develop 대상 PR만 판정한다')
        if not dry_run:
            request('POST', f'/repos/{repo}/statuses/{pr["head"]["sha"]}', {
                'state': 'success', 'context': STATUS_CONTEXT, 'description': 'develop 대상 PR이 아니라 판정하지 않는다'})
        return

    done, head = evaluate(repo, number, dry_run, action, event_label)
    if dry_run or done:
        return
    waited = 0
    while waited < WAIT_SECONDS:
        time.sleep(POLL_SECONDS)
        waited += POLL_SECONDS
        if codex_state(repo, number, head)[0]:
            evaluate(repo, number, dry_run, action='', event_label='')  # 첫 계산에서 라벨 처리와 기록을 마쳤다
            return
    print(f'Codex 리뷰를 {WAIT_SECONDS // 60}분 기다렸지만 끝나지 않았다. 라벨을 바꾸면 다시 계산한다')


if __name__ == '__main__':
    main()
