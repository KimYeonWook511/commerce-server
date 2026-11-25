"""run.sh로 잰 회차들의 응답 시간을 InfluxDB에서 구간별로 잘라 마크다운 표로 뽑는다.

사용: python3 load-test/slice.py <회차> [<회차> ...] [--split-metric sold_out_base_duration]

구간은 트래픽 가정의 시나리오 구성(기준 60초 → 여유 확인 60초)을 따르고, 요청을 보낸 시각으로 나눈다.
k6는 응답을 받은 시각에 걸린 시간을 기록하므로 보낸 시각은 "기록 시각 - 걸린 시간"이다.
응답 시각으로 나누면 줄이 쌓여 응답이 늦은 회차일수록 경계가 뒤로 밀린다.
- 여유 확인 구간 시작은 이름이 _double_duration으로 끝나는 metric 중 가장 먼저 보낸 요청의 시각이다.
- 기준 구간은 그 60초 앞부터다. 기준 구간을 앞뒤로 나누는 시각은 기본이 30초 뒤이고,
  --split-metric을 주면 그 metric 중 가장 먼저 보낸 요청의 시각(예: 품절 응답을 받은 첫 요청)이다.
- 여유 확인 metric은 그 구간에 보낸 요청만 기록하므로 전부 센다. 처리 속도는 그 건수를 60초로 나눈 값이다.
"""
import argparse
import json
import os
import sys
import urllib.parse
import urllib.request

STAGE_MS = 60_000


def query(url, q):
    params = urllib.parse.urlencode({'db': 'k6', 'q': q, 'epoch': 'ms', 'chunked': 'true', 'chunk_size': 20000})
    with urllib.request.urlopen(f'{url}/query?{params}') as res:
        lines = res.read().decode().splitlines()
    rows = []
    for line in lines:
        for result in json.loads(line).get('results', []):
            if 'error' in result:
                sys.exit(f"InfluxDB 오류: {result['error']}")
            for series in result.get('series', []):
                rows.extend(series['values'])
    return rows


def samples(url, metric, run):
    """(보낸 시각 ms, 걸린 시간 ms) 목록."""
    rows = query(url, f"SELECT value FROM \"{metric}\" WHERE run='{run}'")
    return [(t - v, v) for t, v in rows]


def percentile(sorted_values, p):
    # InfluxDB의 percentile()과 같은 nearest rank 방식
    i = int(len(sorted_values) * p / 100 + 0.5) - 1
    return sorted_values[min(max(i, 0), len(sorted_values) - 1)]


def stats(durations):
    if not durations:
        return None
    values = sorted(durations)
    return {'n': len(values), 'p50': percentile(values, 50), 'p95': percentile(values, 95), 'p99': percentile(values, 99)}


def fmt_ms(v):
    if v is None:
        return '-'
    return f'{v / 1000:.2f}s' if v >= 1000 else f'{v:.1f}ms'


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('runs', nargs='+', help='run.sh가 붙인 회차 이름(run 태그)')
    parser.add_argument('--split-metric', help='기준 구간을 이 metric 중 가장 먼저 보낸 요청의 시각에서 앞뒤로 나눈다')
    parser.add_argument('--influx', default=os.environ.get('INFLUX_URL', 'http://localhost:18086'))
    args = parser.parse_args()

    metrics = sorted(
        row[0] for row in query(args.influx, 'SHOW MEASUREMENTS')
        if row[0].endswith('_base_duration') or row[0].endswith('_double_duration')
    )

    columns = {}
    for run in args.runs:
        data = {m: samples(args.influx, m, run) for m in metrics}
        double_sent = [start for m in metrics if m.endswith('_double_duration') for start, _ in data[m]]
        if not double_sent:
            sys.exit(f'회차 {run}의 여유 확인 구간 기록이 없다')
        double_start = min(double_sent)
        base_start = double_start - STAGE_MS
        split = base_start + STAGE_MS // 2
        if args.split_metric:
            split_sent = [start for start, _ in samples(args.influx, args.split_metric, run)]
            split = min(split_sent) if split_sent else split

        cells = {}
        if args.split_metric:
            cells[(args.split_metric, '기준 시작부터 첫 요청까지')] = f'{(split - base_start) / 1000:.0f}초'
        for metric in metrics:
            if metric.endswith('_double_duration'):
                segments = {'여유 확인': [d for _, d in data[metric]]}
            else:
                segments = {
                    '기준 앞': [d for start, d in data[metric] if start < split],
                    '기준 뒤': [d for start, d in data[metric] if start >= split],
                }
            for name, durations in segments.items():
                s = stats(durations)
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
