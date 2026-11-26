"""Claude Code PreToolUse hook. pre-PR 리뷰를 하지 않고 `gh pr create`를 실행하면 막는다.

pre-pr-review skill이 리뷰한 커밋을 `git rev-parse --git-path pre-pr-review` 파일에 남긴다. worktree마다 따로 있고
저장소에는 올라가지 않는다. 그 커밋이 이 브랜치에만 있는 커밋이어야 통과한다.
"""
import json
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path

SEPARATOR_CHARS = ';&|()\n'
# 나눌 수 없는 명령에서 맨 앞(또는 `cd 폴더 &&` 뒤)의 `[VAR=값 ...] gh [옵션 ...] pr create`
FALLBACK = re.compile(r'\s*(?:cd\s+([^\s;&|]+)\s*&&\s*)?(?:\w+=\S*\s+)*gh\s+(?:-\S+\s+(?:[^-\s]\S*\s+)?)*pr\s+create\b')


def deny(reason, todo='이 저장소의 `pre-pr-review` skill로 리뷰한 뒤 다시 만든다'):
    print(json.dumps({'hookSpecificOutput': {
        'hookEventName': 'PreToolUse',
        'permissionDecision': 'deny',
        'permissionDecisionReason': f'{reason}. {todo}.',
    }}, ensure_ascii=False))
    sys.exit(0)


def git(cwd, *args):
    result = subprocess.run(['git', '-C', cwd, *args], capture_output=True, text=True)
    return result.stdout.strip() if result.returncode == 0 else None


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


def is_pr_create(words):
    """`gh [옵션 ...] pr create`인가. `--repo 저장소`처럼 값을 받는 옵션이 앞에 와도 찾는다."""
    if words[:1] != ['gh']:
        return False
    i = 1
    while i < len(words) and words[i].startswith('-'):
        i += 2 if words[i] in ('-R', '--repo') else 1
    return words[i:i + 2] == ['pr', 'create']


def check(cwd):
    marker = git(cwd, 'rev-parse', '--git-path', 'pre-pr-review')
    try:
        sha = (Path(cwd) / marker).read_text().strip() if marker else ''
    except OSError:
        sha = ''
    if not sha:
        deny('이 worktree에 pre-PR 리뷰 기록이 없다')
    if git(cwd, 'rev-parse', '--verify', '-q', 'origin/develop') is None:
        deny('로컬에 `origin/develop`이 없어 리뷰한 커밋이 이 브랜치에만 있는지 확인하지 못한다',
             '`git fetch origin develop` 뒤 다시 만든다')
    on_branch = git(cwd, 'merge-base', '--is-ancestor', sha, 'HEAD') is not None
    on_develop = git(cwd, 'merge-base', '--is-ancestor', sha, 'origin/develop') is not None
    if not on_branch or on_develop:
        deny(f'기록된 리뷰 커밋 `{sha[:7]}`이 이 브랜치에만 있는 커밋이 아니다. 다른 브랜치에서 한 리뷰다')


def main():
    data = json.load(sys.stdin)
    command = data.get('tool_input', {}).get('command', '')
    if 'gh' not in command or 'create' not in command:
        return
    cwd = data.get('cwd') or '.'
    try:
        parsed = list(segments(command))
    except ValueError:
        m = FALLBACK.match(command)
        if m:
            check(str(Path(cwd) / os.path.expanduser(m.group(1))) if m.group(1) else cwd)
        return
    for words in parsed:
        while words and '=' in words[0] and not words[0].startswith('-'):
            words = words[1:]  # FOO=bar gh pr create
        if words[:1] == ['cd'] and len(words) > 1:
            cwd = str(Path(cwd) / os.path.expanduser(words[1]))
        elif is_pr_create(words):
            check(cwd)


if __name__ == '__main__':
    main()
