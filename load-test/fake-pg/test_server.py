"""가짜 결제사의 장애 설정과 취소 기록 테스트. 서버를 빈 포트에 띄워 HTTP로 부른다.

실행: python3 -I -m unittest discover -s load-test/fake-pg
"""
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request

SERVER = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'server.py')
HANG_MS = 300


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


class FakePgTestCase(unittest.TestCase):
    env = {}

    def setUp(self):
        self.port = free_port()
        env = {k: v for k, v in os.environ.items() if not k.startswith('FAKE_PG_')}
        env.update(self.env, FAKE_PG_PORT=str(self.port))
        self.stderr = tempfile.TemporaryFile()
        self.addCleanup(self.stderr.close)
        self.process = subprocess.Popen([sys.executable, '-I', SERVER], env=env,
                                        stdout=subprocess.DEVNULL, stderr=self.stderr)
        self.addCleanup(self.stop_server)
        deadline = time.monotonic() + 5
        while True:
            try:
                self.stats()
                return
            except OSError:
                if time.monotonic() > deadline:
                    raise
                time.sleep(0.05)

    def stop_server(self):
        self.process.kill()
        self.process.wait()

    def call(self, method, path, body=None, content_type='application/json'):
        request = urllib.request.Request(f'http://127.0.0.1:{self.port}{path}', data=body, method=method)
        if body is not None:
            request.add_header('Content-Type', content_type)
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def stats(self):
        return self.call('GET', '/__stats')[1]

    def server_stderr(self):
        self.stderr.seek(0)
        return self.stderr.read().decode()

    def change_fault(self, body):
        raw = body if isinstance(body, bytes) else json.dumps(body).encode()
        return self.call('POST', '/__fault', raw)

    def timed_approve(self, key):
        form = urllib.parse.urlencode({'paymentId': f'FAKE.{key}.1000.1'}).encode()
        started = time.monotonic()
        status, payload = self.call('POST', '/approve', form, 'application/x-www-form-urlencoded')
        return status, payload, (time.monotonic() - started) * 1000


class RuntimeFaultTest(FakePgTestCase):

    def test_changed_fault_applies_from_next_request(self):
        status, _ = self.change_fault({'endpoint': 'APPROVE', 'hang_rate': 1, 'hang_ms': HANG_MS})
        self.assertEqual(status, 200)

        _, payload, elapsed = self.timed_approve('held')
        self.assertEqual(payload['code'], 'Success')
        self.assertGreaterEqual(elapsed, HANG_MS)

        self.change_fault({'endpoint': 'APPROVE', 'hang_rate': 0})
        _, payload, elapsed = self.timed_approve('normal')
        self.assertEqual(payload['code'], 'Success')
        self.assertLess(elapsed, HANG_MS)

    def test_only_given_values_change(self):
        self.change_fault({'endpoint': 'APPROVE', 'delay_ms': 5, 'fail_code': 'Timeout'})
        self.change_fault({'endpoint': 'APPROVE', 'hang_ms': 1234})

        faults = self.stats()['faults_config']
        self.assertEqual(faults['APPROVE']['delay_ms'], 5)
        self.assertEqual(faults['APPROVE']['fail_code'], 'Timeout')
        self.assertEqual(faults['APPROVE']['hang_ms'], 1234)
        self.assertEqual(faults['CANCEL']['hang_ms'], 70000)

    def test_invalid_change_is_rejected_without_changing_config(self):
        before = self.stats()['faults_config']
        invalid = [
            {'endpoint': 'REFUND', 'hang_rate': 1},
            {'hang_rate': 1},
            {'endpoint': 'APPROVE'},
            {'endpoint': 'APPROVE', 'hang_rate': 1.5},
            {'endpoint': 'APPROVE', 'hang_rate': '1'},
            {'endpoint': 'APPROVE', 'hang_rate': True},
            {'endpoint': 'APPROVE', 'hang_ms': -1},
            {'endpoint': 'APPROVE', 'hang_ms': 1.5},
            {'endpoint': 'APPROVE', 'fail_code': ''},
            # 맞는 값이 섞여 있어도 하나라도 틀리면 아무것도 바꾸지 않는다
            {'endpoint': 'APPROVE', 'hang_rate': 1, 'unknown': 1},
            ['APPROVE'],
            b'not json',
        ]
        for body in invalid:
            with self.subTest(body=body):
                status, _ = self.change_fault(body)
                self.assertEqual(status, 400)
                self.assertEqual(self.stats()['faults_config'], before)
        self.assertFalse(self.stats()['faults_ever_on'])

    def test_faults_ever_on_stays_after_reverting_to_normal(self):
        self.assertFalse(self.stats()['faults_ever_on'])

        self.change_fault({'endpoint': 'HISTORY', 'error_rate': 0.5})
        self.change_fault({'endpoint': 'HISTORY', 'error_rate': 0})

        stats = self.stats()
        self.assertEqual(stats['faults_config']['HISTORY']['error_rate'], 0)
        self.assertTrue(stats['faults_ever_on'])

    def test_short_delay_does_not_count_as_fault(self):
        self.change_fault({'endpoint': 'APPROVE', 'delay_ms': 100, 'delay_max_ms': 3000})

        self.assertFalse(self.stats()['faults_ever_on'])

    def test_long_delay_ms_alone_counts_as_fault(self):
        # 지연은 delay_ms와 delay_max_ms 중 큰 값까지 걸리므로 delay_ms만 길게 바꿔도 장애다
        self.change_fault({'endpoint': 'APPROVE', 'delay_ms': 15000})

        self.assertTrue(self.stats()['faults_ever_on'])


class CancelsTest(FakePgTestCase):

    def cancel(self, payment_id, amount, attempt_key, idempotency_key):
        form = urllib.parse.urlencode({'paymentId': payment_id, 'cancelAmount': amount,
                                       'merchantPayTransactionKey': attempt_key}).encode()
        request = urllib.request.Request(f'http://127.0.0.1:{self.port}/cancel', data=form, method='POST')
        request.add_header('Content-Type', 'application/x-www-form-urlencoded')
        request.add_header('X-NaverPay-Idempotency-Key', idempotency_key)
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                return response.status
        except urllib.error.HTTPError as e:
            return e.code

    def test_lists_only_executed_cancels_with_attempt_key(self):
        self.timed_approve('pay')
        payment_id = 'FAKE.pay.1000.1'

        self.assertEqual(self.cancel(payment_id, 300, 'refund-a-0', 'refund-a-0'), 200)
        # 같은 멱등키의 재요청은 앞 응답을 돌려줄 뿐 취소를 다시 실행하지 않는다
        self.assertEqual(self.cancel(payment_id, 300, 'refund-a-0', 'refund-a-0'), 409)
        self.assertEqual(self.cancel(payment_id, 200, 'refund-b-1', 'refund-b-1'), 200)
        # 남은 금액을 넘는 취소는 실행되지 않는다
        self.assertEqual(self.cancel(payment_id, 5000, 'refund-c-0', 'refund-c-0'), 200)

        status, cancels = self.call('GET', '/__cancels')
        self.assertEqual(status, 200)
        self.assertEqual(cancels, [
            {'paymentId': payment_id, 'merchantPayTransactionKey': 'refund-a-0', 'amount': 300},
            {'paymentId': payment_id, 'merchantPayTransactionKey': 'refund-b-1', 'amount': 200},
        ])


class ChunkedBodyTest(FakePgTestCase):

    def test_next_request_on_same_connection_after_chunked_body(self):
        body = b'{"approvalType":"CANCEL","pageNumber":1,"rowsPerPage":100}'
        with socket.create_connection(('127.0.0.1', self.port), timeout=5) as conn:
            stream = conn.makefile('rb')
            conn.sendall(b'POST /history/FAKE.pay.1000.1 HTTP/1.1\r\nHost: fake\r\n'
                         b'Content-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n'
                         + b'%x\r\n' % len(body) + body + b'\r\n0\r\n\r\n')
            self.assertEqual(self.read_status(stream), 200)

            conn.sendall(b'GET /__stats HTTP/1.1\r\nHost: fake\r\n\r\n')
            self.assertEqual(self.read_status(stream), 200)

    def test_connection_closed_mid_chunked_body_leaves_no_error(self):
        with socket.create_connection(('127.0.0.1', self.port), timeout=5) as conn:
            conn.sendall(b'POST /history/FAKE.pay.1000.1 HTTP/1.1\r\nHost: fake\r\n'
                         b'Transfer-Encoding: chunked\r\n\r\n3a\r\n{"approvalType"')
        time.sleep(0.2)

        self.assertEqual(self.stats()['history_calls'], 0)
        self.assertNotIn('Traceback', self.server_stderr())

    @staticmethod
    def read_status(stream):
        status = int(stream.readline().split()[1])
        length = 0
        while (line := stream.readline()) not in (b'\r\n', b''):
            name, _, value = line.decode().partition(':')
            if name.lower() == 'content-length':
                length = int(value)
        stream.read(length)
        return status


class StartupFaultTest(FakePgTestCase):
    env = {'FAKE_PG_APPROVE_HANG_RATE': '1', 'FAKE_PG_APPROVE_HANG_MS': str(HANG_MS)}

    def test_env_fault_applies_from_start(self):
        stats = self.stats()
        self.assertEqual(stats['faults_config']['APPROVE']['hang_rate'], 1)
        self.assertTrue(stats['faults_ever_on'])

        _, payload, elapsed = self.timed_approve('held')
        self.assertEqual(payload['code'], 'Success')
        self.assertGreaterEqual(elapsed, HANG_MS)

        self.assertEqual(self.stats()['faults'], 1)


if __name__ == '__main__':
    unittest.main()
