"""risk score 변경 규모 축의 파일 수·줄 수를 종류별로 센다.

    python3 scope.py <base> <head 커밋>

세는 기준은 docs/conventions/review.md의 "2. 📏 변경 규모"와 같아야 한다.
"""
import subprocess
import sys

RECORD = 'docs/spec-harness/'
TEST = 'src/test/'
MAIN = 'src/main/'


def numstat(base, commit):
    """(추가, 삭제, 경로)를 낸다. 이름을 바꾼 파일은 새 경로로, 바이너리는 0줄로 본다."""
    out = subprocess.run(['git', 'diff', '--numstat', '-z', f'{base}...{commit}'],
                         capture_output=True, text=True, check=True).stdout
    fields = out.split('\0')
    i = 0
    while i < len(fields) and fields[i]:
        added, deleted, path = fields[i].split('\t', 2)
        if not path:  # 이름 바꿈: 다음 두 칸이 옛 경로와 새 경로다
            path = fields[i + 2]
            i += 2
        i += 1
        yield (0 if added == '-' else int(added)), (0 if deleted == '-' else int(deleted)), path


def count(base, commit):
    kinds = {k: {'files': 0, 'added': 0, 'deleted': 0} for k in ('main', 'test', 'other', 'record', 'new_test')}
    for added, deleted, path in numstat(base, commit):
        if path.startswith(RECORD):
            kind = kinds['record']
        elif path.startswith(TEST):
            kinds['new_test']['added'] += added
            if not deleted:
                continue
            kind, added = kinds['test'], 0
        else:
            kind = kinds['main' if path.startswith(MAIN) else 'other']
        kind['files'] += 1
        kind['added'] += added
        kind['deleted'] += deleted
    counted = [kinds[k] for k in ('main', 'test', 'other')]
    kinds['total'] = {'files': sum(k['files'] for k in counted),
                      'lines': sum(k['added'] + k['deleted'] for k in counted)}
    return kinds


FILE_STEPS = ((5, 0), (10, 3), (20, 6), (30, 8))  # (이하, 점수). 넘으면 10점
LINE_STEPS = ((100, 0), (300, 3), (800, 6), (2000, 8))


def table_score(kinds):
    """파일 수 점수와 줄 수 점수의 합. 여러 도메인에 걸쳐 붙는 점수는 들지 않는다."""
    def step(n, steps):
        return next((score for limit, score in steps if n <= limit), 10)
    return step(kinds['total']['files'], FILE_STEPS) + step(kinds['total']['lines'], LINE_STEPS)


def describe(kinds):
    """댓글에 그릴 두 줄(센 것, 세지 않은 것)을 낸다."""
    def part(name, k):
        nums = [n for n in (f'+{k["added"]:,}' if k['added'] else '', f'−{k["deleted"]:,}' if k['deleted'] else '') if n]
        return f'{name} {k["files"]}파일 ' + (' '.join(nums) or '0줄')

    counted = [part(name, kinds[key]) for key, name in (('main', '운영 코드'), ('test', '기존 테스트'), ('other', '그 밖'))
               if kinds[key]['files']]
    total = kinds['total']
    counted_line = (' · '.join(counted) or '없음') + f' (합계 {total["files"]}파일 {total["lines"]:,}줄)'
    skipped = []
    if kinds['record']['files']:
        skipped.append(part('작업 기록', kinds['record']))
    if kinds['new_test']['added']:
        skipped.append(f'테스트에 더한 줄 +{kinds["new_test"]["added"]:,}')
    return counted_line, ' · '.join(skipped) or '없음'


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    counted, skipped = describe(count(*sys.argv[1:]))
    print(f'센 것: {counted}\n세지 않은 것: {skipped}')


if __name__ == '__main__':
    main()
