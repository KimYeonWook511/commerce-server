"""측정 뒤 환불 판정. 가짜 결제사와 DB에서 읽어 온 값만 받아 판정하고, 읽는 일은 스크립트가 한다.

- reconcile: 가짜 결제사가 실행한 취소를 환불 한 건씩 묶어 DB 환불과 대조한다(verify.sh가 부른다).
- wait_verdict: 처리 중인 환불이 다 끝났는지, 더 기다릴지 정한다(wait-refunds.sh가 부른다).

사용: <상태\\t건수 줄> | python3 -I refund_ledger.py wait --elapsed <초> --limit <초>
      → "waiting", "passed\\t<메시지>", "failed\\t<메시지>" 중 한 줄을 출력한다.
"""
import argparse
import collections
import sys
from dataclasses import dataclass

# 우리 서버가 결제사에 보내는 시도 키는 환불 사건 키(refund_key) + 이 구분자 + 시도 번호다
ATTEMPT_SEPARATOR = '-'
PENDING = ('READY', 'IN_PROGRESS', 'UNKNOWN')


def refund_key_of(attempt_key):
    """시도 키에서 사건 키를 떼어 낸다. 사건 키 안에도 구분자가 있을 수 있어 마지막 구분자에서 자른다.
    형식이 다르면 그대로 돌려줘 어느 환불과도 맞지 않게 한다."""
    if not attempt_key:
        return attempt_key
    key, separator, seq = attempt_key.rpartition(ATTEMPT_SEPARATOR)
    return key if separator and seq.isdigit() else attempt_key


@dataclass
class Reconciliation:
    cancelled_twice: list
    succeeded_without_cancel: list
    cancelled_not_succeeded: list


def reconcile(cancels, refund_statuses):
    """cancels: 가짜 결제사가 실행한 취소([{'merchantPayTransactionKey': ...}, ...]).
    refund_statuses: DB의 {refund_key: status}. 세 목록 모두 비어야 맞는다.

    건수 합계로 보면 한 환불이 두 번 나가고 다른 환불이 안 나갔을 때 맞아 보이므로 환불 한 건씩 묶는다."""
    cancels_by_refund = collections.Counter(refund_key_of(c['merchantPayTransactionKey']) for c in cancels)
    return Reconciliation(
        cancelled_twice=sorted((k for k, n in cancels_by_refund.items() if n > 1), key=str),
        succeeded_without_cancel=sorted(
            k for k, status in refund_statuses.items() if status == 'SUCCEEDED' and k not in cancels_by_refund),
        cancelled_not_succeeded=sorted(
            (k for k in cancels_by_refund if refund_statuses.get(k) != 'SUCCEEDED'), key=str),
    )


@dataclass
class WaitVerdict:
    state: str  # waiting · passed · failed
    message: str = ''


def wait_verdict(counts_by_status, elapsed_seconds, limit_seconds):
    """counts_by_status: DB의 {환불 상태: 건수}.

    처리 중인 환불이 0건이 되면 끝이다. 그때 MANUAL_REVIEW가 있으면 실패로 본다. 자동으로 더 진행하지 않아
    돈이 돌아가지 않은 상태라서다. 상한을 넘어도 처리 중인 환불이 남으면 실패다."""
    pending = sum(counts_by_status.get(status, 0) for status in PENDING)
    if pending == 0:
        manual_review = counts_by_status.get('MANUAL_REVIEW', 0)
        if manual_review:
            return WaitVerdict('failed', f'처리 중인 환불은 0건이지만 MANUAL_REVIEW 환불이 {manual_review:,}건 있다')
        return WaitVerdict('passed', f'모든 환불이 SUCCEEDED다. 걸린 시간 {elapsed_seconds:,}초')
    if elapsed_seconds >= limit_seconds:
        detail = ', '.join(f'{s} {counts_by_status[s]:,}' for s in PENDING if counts_by_status.get(s))
        return WaitVerdict('failed', f'상한 {limit_seconds:,}초가 지나도 처리 중인 환불이 {pending:,}건 남았다 ({detail})')
    return WaitVerdict('waiting')


def read_counts(lines):
    counts = {}
    for line in lines:
        if line.strip():
            status, count = line.rstrip('\n').split('\t')
            counts[status] = int(count)
    return counts


def main(argv):
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest='command', required=True)
    wait = commands.add_parser('wait')
    wait.add_argument('--elapsed', type=int, required=True)
    wait.add_argument('--limit', type=int, required=True)
    args = parser.parse_args(argv)

    verdict = wait_verdict(read_counts(sys.stdin), args.elapsed, args.limit)
    print(verdict.state if verdict.state == 'waiting' else f'{verdict.state}\t{verdict.message}')


if __name__ == '__main__':
    main(sys.argv[1:])
