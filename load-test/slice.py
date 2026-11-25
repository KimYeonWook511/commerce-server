"""run.sh로 잰 회차들의 응답 시간을 InfluxDB에서 구간별로 잘라 마크다운 표로 뽑는다.

사용: python3 load-test/slice.py <회차> [<회차> ...] [--split-metric sold_out_base_duration]

구간은 트래픽 가정의 시나리오 구성(기준 60초 → 여유 확인 60초)을 따른다.
- 여유 확인 구간 시작은 이름이 _double_duration으로 끝나는 metric의 첫 기록 시각이다.
- 기준 구간은 그 60초 앞부터다. 기준 구간을 앞뒤로 나누는 시각은 기본이 30초 뒤이고,
  --split-metric을 주면 그 metric의 첫 기록 시각(예: 품절 응답이 처음 나온 때)이다.
- 여유 확인 구간에 보낸 요청은 구간이 끝난 뒤에도 응답이 오므로 30초를 더 본다.
  처리 속도는 이 구간의 응답 수를 60초로 나눈 값이다.
"""
import argparse
import json
import os
import sys
import urllib.parse
import urllib.request

STAGE_MS = 60_000
DRAIN_MS = 30_000


def query(url, q):
    params = urllib.parse.urlencode({'db': 'k6', 'q': q, 'epoch': 'ms'})
    with urllib.request.urlopen(f'{url}/query?{params}') as res:
        body = json.load(res)
    rows = []
    for result in body.get('results', []):
        if 'error' in result:
            sys.exit(f"InfluxDB 오류: {result['error']}")
        for series in result.get('series', []):
            rows.extend(series['values'])
    return rows


def first_time(url, metric, run):
    rows = query(url, f"SELECT first(value) FROM \"{metric}\" WHERE run='{run}'")
    return rows[0][0] if rows else None


def stats(url, metric, run, start, end):
    rows = query(
        url,
        f"SELECT count(value), percentile(value,50), percentile(value,95), percentile(value,99) "
        f"FROM \"{metric}\" WHERE run='{run}' AND time >= {start}ms AND time < {end}ms",
    )
    if not rows or rows[0][1] is None:
        return None
    _, count, p50, p95, p99 = rows[0]
    return {'n': count, 'p50': p50, 'p95': p95, 'p99': p99}


def fmt_ms(v):
    if v is None:
        return '-'
    return f'{v / 1000:.2f}s' if v >= 1000 else f'{v:.1f}ms'


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('runs', nargs='+', help='run.sh가 붙인 회차 이름(run 태그)')
    parser.add_argument('--split-metric', help='기준 구간을 이 metric의 첫 기록 시각에서 앞뒤로 나눈다')
    parser.add_argument('--influx', default=os.environ.get('INFLUX_URL', 'http://localhost:18086'))
    args = parser.parse_args()

    metrics = sorted(
        row[0] for row in query(args.influx, 'SHOW MEASUREMENTS')
        if row[0].endswith('_base_duration') or row[0].endswith('_double_duration')
    )

    columns = {}
    for run in args.runs:
        double_starts = [t for t in (first_time(args.influx, m, run) for m in metrics if m.endswith('_double_duration')) if t]
        if not double_starts:
            sys.exit(f'회차 {run}의 여유 확인 구간 기록이 없다')
        double_start = min(double_starts)
        base_start = double_start - STAGE_MS
        split = base_start + STAGE_MS // 2
        if args.split_metric:
            split = first_time(args.influx, args.split_metric, run) or split
        segments = {
            '기준 앞': (base_start, split),
            '기준 뒤': (split, double_start),
            '여유 확인': (double_start, double_start + STAGE_MS + DRAIN_MS),
        }
        cells = {}
        if args.split_metric:
            cells[(args.split_metric, '기준 시작부터 첫 기록까지')] = f'{(split - base_start) / 1000:.0f}초'
        for metric in metrics:
            names = ['여유 확인'] if metric.endswith('_double_duration') else ['기준 앞', '기준 뒤']
            for name in names:
                s = stats(args.influx, metric, run, *segments[name])
                if s is None:
                    continue
                cells[(metric, f'{name} 건수')] = f"{s['n']:,}"
                for p in ('p50', 'p95', 'p99'):
                    cells[(metric, f'{name} {p}')] = fmt_ms(s[p])
                if name == '여유 확인':
                    cells[(metric, '여유 확인 초당 처리')] = f"{s['n'] / (STAGE_MS / 1000):,.0f}"
        columns[run] = cells

    rows = []
    for cells in columns.values():
        for key in cells:
            if key not in rows:
                rows.append(key)

    print('| metric | 구간 | ' + ' | '.join(args.runs) + ' |')
    print('|---|---|' + '---|' * len(args.runs))
    for metric, label in rows:
        values = [columns[run].get((metric, label), '-') for run in args.runs]
        print(f'| {metric} | {label} | ' + ' | '.join(values) + ' |')


if __name__ == '__main__':
    main()
