"""측정 뒤 환불 대조·대기 판정 테스트.

실행: python3 -I -m unittest discover -s load-test/fake-pg
"""
import os
import subprocess
import sys
import unittest

from refund_ledger import refund_key_of, reconcile, wait_verdict

LEDGER = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'refund_ledger.py')


def cancel(attempt_key):
    return {'paymentId': 'FAKE.pay.1000.1', 'merchantPayTransactionKey': attempt_key, 'amount': 1000}


class ReconcileTest(unittest.TestCase):

    def assert_counts(self, result, twice, without_cancel, not_succeeded):
        self.assertEqual(
            (len(result.cancelled_twice), len(result.succeeded_without_cancel), len(result.cancelled_not_succeeded)),
            (twice, without_cancel, not_succeeded))

    def test_one_cancel_per_refund_matches(self):
        result = reconcile([cancel('r1-0'), cancel('r2-3')], {'r1': 'SUCCEEDED', 'r2': 'SUCCEEDED'})

        self.assert_counts(result, 0, 0, 0)

    def test_two_cancels_with_different_attempt_keys_count_as_executed_twice(self):
        result = reconcile([cancel('r1-0'), cancel('r1-1'), cancel('r2-0')], {'r1': 'SUCCEEDED', 'r2': 'SUCCEEDED'})

        self.assert_counts(result, 1, 0, 0)
        self.assertEqual(result.cancelled_twice, ['r1'])

    def test_succeeded_refund_without_cancel(self):
        result = reconcile([cancel('r1-0')], {'r1': 'SUCCEEDED', 'r2': 'SUCCEEDED'})

        self.assert_counts(result, 0, 1, 0)
        self.assertEqual(result.succeeded_without_cancel, ['r2'])

    def test_cancel_for_refund_not_succeeded(self):
        result = reconcile([cancel('r1-0'), cancel('r2-0')], {'r1': 'SUCCEEDED', 'r2': 'UNKNOWN', 'r3': 'READY'})

        self.assert_counts(result, 0, 0, 1)
        self.assertEqual(result.cancelled_not_succeeded, ['r2'])

    def test_refund_key_with_separator_inside_is_cut_at_last_separator(self):
        self.assertEqual(refund_key_of('a1b2-c3d4-12'), 'a1b2-c3d4')
        # 사건 키 하나가 다른 사건 키의 앞부분과 같아도 섞이지 않는다
        result = reconcile([cancel('r1-0'), cancel('r1-2-0')], {'r1': 'SUCCEEDED', 'r1-2': 'SUCCEEDED'})
        self.assert_counts(result, 0, 0, 0)


class WaitVerdictTest(unittest.TestCase):

    def test_passes_with_elapsed_time_when_all_refunds_succeeded(self):
        verdict = wait_verdict({'SUCCEEDED': 10}, 125, 3600)

        self.assertEqual(verdict.state, 'passed')
        self.assertIn('125', verdict.message)

    def test_keeps_waiting_within_limit(self):
        verdict = wait_verdict({'READY': 3, 'SUCCEEDED': 7}, 60, 3600)

        self.assertEqual(verdict.state, 'waiting')

    def test_fails_with_remaining_count_after_limit(self):
        verdict = wait_verdict({'READY': 3, 'UNKNOWN': 2, 'SUCCEEDED': 7}, 3600, 3600)

        self.assertEqual(verdict.state, 'failed')
        self.assertIn('5건', verdict.message)

    def test_manual_review_fails_even_when_nothing_is_pending(self):
        # 자동으로 더 진행하지 않아 돈이 돌아가지 않은 상태라 끝난 것으로 보지 않는다
        verdict = wait_verdict({'MANUAL_REVIEW': 1, 'SUCCEEDED': 9}, 30, 3600)

        self.assertEqual(verdict.state, 'failed')
        self.assertIn('MANUAL_REVIEW 환불이 1건', verdict.message)

    def test_cli_reads_status_counts_from_stdin(self):
        def run(stdin):
            return subprocess.run([sys.executable, '-I', LEDGER, 'wait', '--elapsed', '7', '--limit', '60'],
                                  input=stdin, capture_output=True, text=True, check=True).stdout

        self.assertTrue(run('SUCCEEDED\t4\n').startswith('passed\t'))
        self.assertEqual(run('IN_PROGRESS\t1\nSUCCEEDED\t3\n'), 'waiting\n')
        self.assertTrue(run('').startswith('passed\t'))


if __name__ == '__main__':
    unittest.main()
