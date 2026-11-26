"""Claude Code PreToolUse hook. pre-PR 리뷰 기록 없이 `gh pr create`를 실행하면 막는다.

PR 본문(--body 또는 --body-file)의 `## pre-PR 리뷰` 절에 이 브랜치에만 있는 커밋이 적혀 있어야 한다.
본문을 읽는 규칙은 CI의 .github/scripts/risk_score.py와 같은 함수를 쓴다.
"""
import json
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / '.github' / 'scripts'))
from risk_score import pre_pr_record  # noqa: E402

SEPARATOR_CHARS = ';&|()\n'
# 나눌 수 없는 명령에서 맨 앞(또는 `cd 폴더 &&` 뒤)의 `[VAR=값 ...] gh [옵션 ...] pr create`
FALLBACK = re.compile(r'\s*(?:cd\s+([^\s;&|]+)\s*&&\s*)?(?:\w+=\S*\s+)*gh\s+(?:-\S+\s+(?:[^-\s]\S*\s+)?)*pr\s+create\b')


def deny(reason):
    print(json.dumps({'hookSpecificOutput': {
        'hookEventName': 'PreToolUse',
        'permissionDecision': 'deny',
        'permissionDecisionReason': f'{reason}. 이 저장소의 `pre-pr-review` skill로 리뷰한 뒤 그 결과를 PR 본문에 넣어 다시 만든다.',
    }}, ensure_ascii=False))
    sys.exit(0)


def git(cwd, *args):
    return subprocess.run(['git', '-C', cwd, *args], capture_output=True, text=True).returncode == 0


def segments(command):
    """명령을 `;`·`&&`·`|` 등으로 나눈 단어 목록들. 따옴표 안의 글자는 나누지 않는다."""
    lexer = shlex.shlex(command, posix=True, punctuation_chars=SEPARATOR_CHARS)
    lexer.whitespace = ' \t'  # 줄바꿈은 명령을 나누는 기호로 남긴다
    lexer.whitespace_split = True
    current = []
    for token in lexer:
        if all(c in SEPARATOR_CHARS for c in token):
            if current:
                yield current
            current = []
        else:
            current.append(token)
    if current:
        yield current


def option(words, *names):
    """--name value, --name=value, -n value 형식의 값들."""
    values = []
    for i, word in enumerate(words):
        for name in names:
            if word == name and i + 1 < len(words):
                values.append(words[i + 1])
            elif name.startswith('--') and word.startswith(name + '='):
                values.append(word.split('=', 1)[1])
    return values


def check(words, cwd, command):
    # --body "$(cat <<'EOF' ... EOF)"의 본문은 나눈 단어보다 명령 원문에 온전히 남는다
    body = command
    for path in option(words, '--body-file', '-F'):
        if path == '-':
            deny('본문을 파이프(`--body-file -`)로 넘기면 hook이 읽지 못한다. `--body`에 직접 쓰거나 `--body-file`에 파일을 준다')
        try:
            body += '\n' + (Path(cwd) / os.path.expanduser(path)).read_text()
        except OSError:
            deny(f'PR 본문 파일 `{path}`을 읽지 못했다')

    if not git(cwd, 'rev-parse', '--verify', '-q', 'origin/develop'):
        deny('로컬에 `origin/develop`이 없어 리뷰한 커밋이 이 브랜치에만 있는지 확인하지 못한다. `git fetch origin develop` 뒤 다시 만든다')
    sha, reason = pre_pr_record(body)
    if not sha:
        deny(f'{reason}. 이 hook은 `--body`에 직접 쓴 본문과 `--body-file` 파일만 읽는다')
    if not git(cwd, 'merge-base', '--is-ancestor', sha, 'HEAD') or git(cwd, 'merge-base', '--is-ancestor', sha, 'origin/develop'):
        deny(f'리뷰한 커밋 `{sha[:7]}`이 이 브랜치에만 있는 커밋이 아니다')


def is_pr_create(words):
    """`gh [옵션 ...] pr create`인가. `--repo 저장소`처럼 값을 받는 옵션이 앞에 와도 찾는다."""
    if words[:1] != ['gh']:
        return False
    i = 1
    while i < len(words) and words[i].startswith('-'):
        i += 2 if words[i] in ('-R', '--repo') else 1
    return words[i:i + 2] == ['pr', 'create']


def main():
    data = json.load(sys.stdin)
    command = data.get('tool_input', {}).get('command', '')
    if 'gh' not in command or 'create' not in command:
        return
    cwd = data.get('cwd') or '.'
    try:
        parsed = list(segments(command))
    except ValueError:
        # heredoc 본문 안의 따옴표 때문에 나누지 못하면 명령 전체를 본문으로 보고 검사한다
        m = FALLBACK.match(command)
        if m:
            check([], str(Path(cwd) / os.path.expanduser(m.group(1))) if m.group(1) else cwd, command)
        return
    for words in parsed:
        while words and '=' in words[0] and not words[0].startswith('-'):
            words = words[1:]  # FOO=bar gh pr create
        if words[:1] == ['cd'] and len(words) > 1:
            cwd = str(Path(cwd) / os.path.expanduser(words[1]))
        elif is_pr_create(words):
            check(words, cwd, command)


if __name__ == '__main__':
    main()
