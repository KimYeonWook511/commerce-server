"""Claude Code PostToolUse hook. `gh pr create`나 `git push`가 성공하면 risk-score skill로 평가하라고 알린다."""
import json
import re
import sys

PR_CREATE = re.compile(r'(^|[;&|(]|\s)(\S*/)?gh\s+(\S+\s+)*?pr\s+create\b')
GIT_OPTIONS = r'''(\s+(-c|-C|--git-dir|--work-tree|--namespace)\s+("[^"]*"|'[^']*'|\S+)|\s+-\S+)*'''  # push 앞에 오는 git 옵션
NOT_DRY_RUN = r'(?!(?:[^;&|\n]|(?<=[<>])&|&(?=>))*\s(?:--dry-run|-[a-zA-Z]*n[a-zA-Z]*)\b)'  # 같은 명령 안의 dry-run만 본다. `2>&1`의 `&`는 명령 구분이 아니다
PUSH = re.compile(r'(^|[;&|(]|\s)git' + GIT_OPTIONS + r'\s+push\b' + NOT_DRY_RUN)


def main():
    data = json.load(sys.stdin)
    command = data.get('tool_input', {}).get('command', '')
    if PR_CREATE.search(command):
        context = 'PR을 만들었다. 이 저장소의 `risk-score` skill로 그 PR을 평가한다.'
    elif PUSH.search(command):
        context = 'push했다. 이 브랜치에 열린 PR이 있으면 이 저장소의 `risk-score` skill로 새 head 커밋을 평가한다.'
    else:
        return
    print(json.dumps({'hookSpecificOutput': {
        'hookEventName': 'PostToolUse',
        'additionalContext': context,
    }}, ensure_ascii=False))


if __name__ == '__main__':
    main()
