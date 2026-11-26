"""Claude Code PreToolUse hook. pre-PR 리뷰 기록 없이 `gh pr create`를 실행하면 막는다.

PR 본문(--body 또는 --body-file)의 `## pre-PR 리뷰` 절에 이 브랜치에만 있는 커밋이 적혀 있어야 한다.
본문을 읽는 규칙은 CI의 .github/scripts/risk_score.py와 같은 함수를 쓴다.
"""
import json
import re
import shlex
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / '.github' / 'scripts'))
from risk_score import pre_pr_record  # noqa: E402


def deny(reason):
    print(json.dumps({'hookSpecificOutput': {
        'hookEventName': 'PreToolUse',
        'permissionDecision': 'deny',
        'permissionDecisionReason': f'{reason}. 이 저장소의 `pre-pr-review` skill로 리뷰한 뒤 그 결과를 PR 본문에 넣어 다시 만든다.',
    }}, ensure_ascii=False))
    sys.exit(0)


def git(cwd, *args):
    return subprocess.run(['git', '-C', cwd, *args], capture_output=True, text=True).returncode == 0


def main():
    data = json.load(sys.stdin)
    command = data.get('tool_input', {}).get('command', '')
    if not re.search(r'\bgh\s+pr\s+create\b', command):
        return
    cwd = data.get('cwd') or '.'

    body = command  # --body "$(cat <<'EOF' ... EOF)"처럼 본문이 명령에 그대로 들어 있는 경우
    try:
        words = shlex.split(command)
    except ValueError:
        words = []
    for i, word in enumerate(words):
        path = word.split('=', 1)[1] if word.startswith('--body-file=') else (
            words[i + 1] if word in ('--body-file', '-F') and i + 1 < len(words) else None)
        if path:
            try:
                body += '\n' + (Path(cwd) / path).read_text()
            except OSError:
                deny(f'PR 본문 파일 `{path}`을 읽지 못했다')

    sha, reason = pre_pr_record(body)
    if not sha:
        deny(f'{reason}. 이 hook은 `--body`에 직접 쓴 본문과 `--body-file` 파일만 읽는다')
    if not git(cwd, 'merge-base', '--is-ancestor', sha, 'HEAD') or git(cwd, 'merge-base', '--is-ancestor', sha, 'origin/develop'):
        deny(f'리뷰한 커밋 `{sha[:7]}`이 이 브랜치에만 있는 커밋이 아니다')


if __name__ == '__main__':
    main()
