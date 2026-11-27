"""Claude Code PostToolUse hook. `gh pr create`나 `git push`가 성공하면 risk-score skill로 평가하라고 알린다."""
import json
import re
import sys

PR_CREATE = re.compile(r'(^|[;&|(]|\s)(\S*/)?gh\s+(\S+\s+)*?pr\s+create\b')
PUSH = re.compile(r'(^|[;&|(]|\s)git\s+(-[cC]\s+\S+\s+|--\S+\s+)*push\b(?![^;&|\n]*--dry-run)')  # git 옵션 뒤의 push도 찾고, dry-run은 같은 명령 안에서만 본다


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
