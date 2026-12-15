"""Claude Code PreToolUse hook. pre-PR 리뷰를 하지 않고 develop 대상으로 `gh pr create`를 실행하면 막는다.

pre-pr-review skill이 리뷰한 커밋을 `git rev-parse --git-path pre-pr-review` 파일에 남긴다. worktree마다 따로 있고
저장소에는 올라가지 않는다. 그 커밋이 이 브랜치에만 있는 커밋이어야 통과한다.
head가 `release/`·`hotfix/` 브랜치인 PR은 검사하지 않는다.
"""
import json
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path

SEPARATOR_CHARS = ';&|()\n'
PREFIX_COMMANDS = ('env', 'command', 'exec', 'nohup', 'time', 'timeout')  # 뒤의 명령을 그대로 실행하는 앞붙임
SHELLS = ('bash', 'sh', 'zsh')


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
    # shlex는 단어 중간의 `#`(`fix#3`)도 주석 시작으로 읽어 뒤 명령을 버린다. 셸처럼 단어 첫 글자의 `#`만 주석이 되게 한다
    command = re.sub(r'(?<=\S)#', '\x01', command)
    command = command.replace('\n', '\n;')  # shlex의 주석 읽기는 줄바꿈까지 먹으므로, 다음 줄이 앞 명령에 붙지 않게 구분 기호를 하나 더 둔다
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
            current.append(token.replace('\x01', '#'))  # 주석 판정용으로 바꿔 둔 `#`을 되돌린다
    if current:
        yield current


def strip_prefix(words):
    """`FOO=bar`, `env [-옵션] FOO=bar`, `timeout 60`처럼 실제 명령 앞에 붙은 말을 뗀다."""
    while words:
        if '=' in words[0] and not words[0].startswith('-'):
            words = words[1:]
        elif os.path.basename(words[0]) in PREFIX_COMMANDS:
            name, words = os.path.basename(words[0]), words[1:]
            while words and words[0].startswith('-'):
                # timeout -s 신호, -k 시간처럼 값을 받는 옵션은 값까지 뗀다
                words = words[2:] if name == 'timeout' and words[0] in ('-s', '-k', '--signal', '--kill-after') else words[1:]
            if name == 'timeout' and words:
                words = words[1:]  # 제한 시간 값
        else:
            return words
    return words


def is_pr_create(words):
    """`gh [옵션 ...] pr create`인가. `/opt/homebrew/bin/gh`처럼 경로가 붙거나 `--repo 저장소` 옵션이 앞에 와도 찾는다."""
    if not words or os.path.basename(words[0]) != 'gh':
        return False
    i = 1
    while i < len(words) and words[i].startswith('-'):
        i += 2 if words[i] in ('-R', '--repo') else 1
    return words[i:i + 2] == ['pr', 'create']


VALUE_OPTIONS = ('-t', '--title', '-b', '--body', '-F', '--body-file', '-B', '--base', '-H', '--head', '-R', '--repo',
                 '-l', '--label', '-a', '--assignee', '-r', '--reviewer', '-m', '--milestone',
                 '-p', '--project', '-T', '--template', '--recover')  # 값을 받는 옵션. 값 안의 `-B`·`-H`를 옵션으로 읽지 않게 건너뛴다


SHORT_VALUE_OPTIONS = 'tbFBHRlarmpT'  # 값을 받는 짧은 옵션 글자
RELEASE_PREFIXES = ('release/', 'hotfix/')


def short_value(word, next_word, target):
    """`-dB main`·`-dBmain`처럼 묶은 짧은 옵션에서 `target` 글자 옵션의 값을 읽는다. `-tFixB`처럼 값을 받는 옵션 뒤의 글자는 그 옵션의 값이다.

    (값, 다음 단어를 값으로 썼는지)를 돌려준다. `target` 옵션이 없으면 값은 None이다.
    """
    for i, letter in enumerate(word[1:], start=1):
        rest = word[i + 1:]
        if letter == target:
            rest = rest.removeprefix('=')  # `-B=main`
            return (rest, False) if rest else (next_word, True)
        if letter in SHORT_VALUE_OPTIONS:
            return None, not rest
    return None, False


def option_value(words, long_name, letter):
    """`long_name`이나 `-letter`로 적은 값. 여러 번 적으면 마지막 값이고, 적지 않으면 None이다."""
    value = None
    i = 0
    while i < len(words):
        word = words[i]
        next_word = words[i + 1] if i + 1 < len(words) else None
        if word == long_name and next_word is not None:
            value = next_word
            i += 1
        elif word.startswith(long_name + '='):
            value = word.split('=', 1)[1]
        elif re.fullmatch(r'-[a-zA-Z]\S*', word):
            found, used_next = short_value(word, next_word, letter)
            if found is not None:
                value = found
            if used_next:
                i += 1
        elif word in VALUE_OPTIONS:
            i += 1
        i += 1
    return value


def base_of(words):
    """`--base`·`-B`로 적은 base. 적지 않으면 GitHub 기본 브랜치인 develop이다."""
    base = option_value(words, '--base', 'B')
    return 'develop' if base is None else base


def head_of(words, cwd):
    """`--head`·`-H`로 적은 head 브랜치. `owner:` 앞부분은 뗀다. 적지 않으면 `cwd`의 현재 브랜치이고, 그것도 모르면 None이다."""
    head = option_value(words, '--head', 'H')
    if head is None:
        return git(cwd, 'branch', '--show-current') or None
    return head.split(':', 1)[-1] or None


def is_release(branch):
    return branch is not None and branch.startswith(RELEASE_PREFIXES)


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


def scan(command, cwd):
    command = command.replace('\\\n', '')  # 셸처럼 줄 끝 `\`로 이은 줄을 한 줄로 붙인다
    try:
        parsed = list(segments(command))
    except ValueError:
        # 따옴표가 짝이 안 맞아 나누지 못하면 base를 믿을 수 없으므로, 어디에든 `gh … pr create`가 있으면 검사한다
        if re.search(r'\bgh\b.*\bpr\s+create\b', command):
            cd = re.match(r'\s*cd\s+([^\s;&|]+)\s*&&', command)
            cwd = str(Path(cwd) / os.path.expanduser(cd.group(1))) if cd else cwd
            if not is_release(git(cwd, 'branch', '--show-current')):
                check(cwd)
        return
    for words in parsed:
        words = strip_prefix(words)
        if not words:
            continue
        name = os.path.basename(words[0])
        if name == 'cd' and len(words) > 1:
            cwd = str(Path(cwd) / os.path.expanduser(words[1]))
        elif name in SHELLS and any(re.fullmatch(r'-[a-zA-Z]*c[a-zA-Z]*', w) for w in words[1:-1]):
            i = next(i for i, w in enumerate(words) if i and re.fullmatch(r'-[a-zA-Z]*c[a-zA-Z]*', w))
            scan(words[i + 1], cwd)  # bash -c, bash -lc
        elif is_pr_create(words) and base_of(words) == 'develop' and not is_release(head_of(words, cwd)):
            check(cwd)


def main():
    data = json.load(sys.stdin)
    command = data.get('tool_input', {}).get('command', '')
    if 'gh' not in command or 'create' not in command:
        return
    scan(command, data.get('cwd') or '.')


if __name__ == '__main__':
    main()
