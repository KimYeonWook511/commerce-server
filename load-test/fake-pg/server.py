"""부하 측정용 가짜 결제사. 네이버페이의 승인·취소·이력 조회에 같은 형식으로 답한다.

사용: python3 load-test/fake-pg/server.py   (설정은 아래 환경 변수, 사용법은 load-test/fake-pg/README.md)

결제창이 없으므로 결제 번호(paymentId)는 k6가 만든다. 번호 안에 결제 키·금액·회원 번호를 담아
(`FAKE.<merchantPayKey>.<금액>.<회원 번호>`) 승인 요청이 오면 번호를 풀어 답한다.
승인·취소 기록은 메모리에 남기고 GET /__stats(건수), GET /__approved(승인한 결제 키),
GET /__cancels(실행한 취소와 시도 키)로 내준다. 측정 뒤 DB와 대조하는 데 쓴다.
장애 설정은 실행 중에 POST /__fault로 바꿀 수 있다.
"""
import json
import os
import random
import threading
import time
import urllib.parse
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get('FAKE_PG_PORT', '18090'))
ENDPOINTS = ('APPROVE', 'CANCEL', 'HISTORY')


def fault_config(endpoint):
    """엔드포인트별 장애 설정. 비율은 0~1이다."""
    def env(name, default):
        return os.environ.get(f'FAKE_PG_{endpoint}_{name}', default)
    return {
        # 모든 요청에 더하는 지연. DELAY_MAX_MS가 더 크면 그 사이에서 요청마다 무작위로 고른다
        'delay_ms': int(env('DELAY_MS', '0')),
        'delay_max_ms': int(env('DELAY_MAX_MS', env('DELAY_MS', '0'))),
        # 처리한 뒤 답하지 않고 붙잡는 비율. 우리 서버는 읽기 제한 시간에 끊겨 결과를 모르게 된다
        'hang_rate': float(env('HANG_RATE', '0')),
        'hang_ms': int(env('HANG_MS', '70000')),
        # 처리하지 않고 500으로 답하는 비율
        'error_rate': float(env('ERROR_RATE', '0')),
        # 처리하지 않고 실패 코드로 답하는 비율
        'fail_rate': float(env('FAIL_RATE', '0')),
        'fail_code': env('FAIL_CODE', 'Fail'),
    }


def is_faulty(fault):
    """결과를 모르는 결제를 만들 수 있는 설정인가. 지연은 우리 서버의 읽기 제한 시간(10초) 이상이면 그렇다."""
    return (fault['hang_rate'] > 0 or fault['error_rate'] > 0 or fault['fail_rate'] > 0
            or max(fault['delay_ms'], fault['delay_max_ms']) >= 10000)


def is_ms(value):
    return isinstance(value, int) and not isinstance(value, bool) and value >= 0


def is_rate(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and 0 <= value <= 1


FAULT_VALIDATORS = {
    'delay_ms': is_ms,
    'delay_max_ms': is_ms,
    'hang_rate': is_rate,
    'hang_ms': is_ms,
    'error_rate': is_rate,
    'fail_rate': is_rate,
    'fail_code': lambda v: isinstance(v, str) and v != '',
}


def changed_fault(request):
    """POST /__fault 본문을 검사해 (엔드포인트, 바뀐 설정)을 돌려준다. 받은 값만 바꾼다. 잘못되면 ValueError."""
    if not isinstance(request, dict):
        raise ValueError('본문은 JSON 객체여야 한다')
    endpoint = request.get('endpoint')
    if endpoint not in ENDPOINTS:
        raise ValueError(f'endpoint는 {", ".join(ENDPOINTS)} 중 하나여야 한다')
    changes = {k: v for k, v in request.items() if k != 'endpoint'}
    if not changes:
        raise ValueError('바꿀 장애 값이 없다')
    for name, value in changes.items():
        validator = FAULT_VALIDATORS.get(name)
        if validator is None:
            raise ValueError(f'알 수 없는 장애 값: {name}')
        if not validator(value):
            raise ValueError(f'잘못된 값: {name}={value!r}')
    return endpoint, {**FAULTS[endpoint], **changes}


FAULTS = {endpoint: fault_config(endpoint) for endpoint in ENDPOINTS}
# 띄운 뒤 장애가 한 번이라도 켜졌는가. 측정 끝에는 정상으로 되돌려 놓으므로 대조는 지금 설정 대신 이 값을 본다
faults_ever_on = any(is_faulty(f) for f in FAULTS.values())

lock = threading.Lock()
payments = {}          # paymentId -> 결제 상태
cancel_replies = {}    # 멱등키 -> 앞서 보낸 취소 응답
stats = {
    'approve_calls': 0,
    'approve_succeeded': 0,
    'approve_succeeded_amount': 0,
    # 이미 승인된 결제에 승인이 다시 온 수. 정상 상태에서는 0이어야 한다
    'approve_repeated': 0,
    'cancel_calls': 0,
    'cancel_succeeded': 0,
    'cancel_succeeded_amount': 0,
    'history_calls': 0,
    'faults': 0,
}
seq = 0


def now_ymdt():
    return datetime.now().strftime('%Y%m%d%H%M%S')


def next_hist_id():
    global seq
    seq += 1
    return f'HIST{seq:012d}'


def decode_payment_id(payment_id):
    """FAKE.<merchantPayKey>.<금액>.<회원 번호>. 결제 키 안에 점이 있어도 뒤에서부터 자른다."""
    if not payment_id or not payment_id.startswith('FAKE.'):
        return None
    try:
        key, amount, member = payment_id[len('FAKE.'):].rsplit('.', 2)
        return key, int(amount), member
    except ValueError:
        return None


def reply(code, body=None, message=None):
    return {'code': code, 'message': message or code, 'body': body}


def approve(form):
    payment_id = form.get('paymentId', '')
    decoded = decode_payment_id(payment_id)
    if decoded is None:
        return 200, reply('Fail', message='알 수 없는 결제 번호')
    merchant_pay_key, amount, member = decoded
    with lock:
        stats['approve_calls'] += 1
        payment = payments.get(payment_id)
        if payment is not None:
            stats['approve_repeated'] += 1
            return 200, reply('AlreadyComplete')
        payment = {
            'merchantPayKey': merchant_pay_key,
            'amount': amount,
            'remaining': amount,
            'payHistId': next_hist_id(),
            'admissionYmdt': now_ymdt(),
            'cancels': [],
        }
        payments[payment_id] = payment
        stats['approve_succeeded'] += 1
        stats['approve_succeeded_amount'] += amount
    return 200, reply('Success', {'detail': {
        'paymentId': payment_id,
        'payHistId': payment['payHistId'],
        'merchantPayKey': merchant_pay_key,
        'merchantUserKey': member,
        'admissionState': 'SUCCESS',
        'admissionYmdt': payment['admissionYmdt'],
        'totalPayAmount': amount,
    }})


def cancel(form, idempotency_key):
    payment_id = form.get('paymentId', '')
    amount = int(form.get('cancelAmount', '0'))
    with lock:
        stats['cancel_calls'] += 1
        if idempotency_key and idempotency_key in cancel_replies:
            # 같은 멱등키가 다시 오면 앞 응답을 409와 함께 그대로 보낸다
            return 409, cancel_replies[idempotency_key]
        payment = payments.get(payment_id)
        if payment is None:
            return 200, reply('InvalidPaymentId')
        if amount <= 0 or amount > payment['remaining']:
            return 200, reply('OverRemainAmount')
        full = amount == payment['amount'] and not payment['cancels']
        payment['remaining'] -= amount
        cancel_record = {
            'merchantPayTransactionKey': form.get('merchantPayTransactionKey'),
            'amount': amount,
            'payHistId': next_hist_id(),
            'admissionYmdt': now_ymdt(),
            'admissionTypeCode': '03' if full else '04',
        }
        payment['cancels'].append(cancel_record)
        stats['cancel_succeeded'] += 1
        stats['cancel_succeeded_amount'] += amount
        response = reply('Success', {
            'paymentId': payment_id,
            'payHistId': cancel_record['payHistId'],
            'cancelYmdt': cancel_record['admissionYmdt'],
            'totalRestAmount': payment['remaining'],
        })
        if idempotency_key:
            cancel_replies[idempotency_key] = response
    return 200, response


def history(payment_id):
    with lock:
        stats['history_calls'] += 1
        payment = payments.get(payment_id)
        items = []
        if payment is not None:
            items.append({
                'paymentId': payment_id,
                'payHistId': payment['payHistId'],
                'merchantPayKey': payment['merchantPayKey'],
                'merchantPayTransactionKey': None,
                'admissionState': 'SUCCESS',
                'admissionTypeCode': '01',
                'admissionYmdt': payment['admissionYmdt'],
                'totalPayAmount': payment['amount'],
            })
            for c in payment['cancels']:
                items.append({
                    'paymentId': payment_id,
                    'payHistId': c['payHistId'],
                    'merchantPayKey': payment['merchantPayKey'],
                    'merchantPayTransactionKey': c['merchantPayTransactionKey'],
                    'admissionState': 'SUCCESS',
                    'admissionTypeCode': c['admissionTypeCode'],
                    'admissionYmdt': c['admissionYmdt'],
                    'totalPayAmount': c['amount'],
                })
    return 200, reply('Success', {
        'list': items,
        'totalCount': len(items),
        'responseCount': len(items),
        'totalPageCount': 1,
        'currentPageNumber': 1,
    })


class Handler(BaseHTTPRequestHandler):
    # 우리 서버의 HTTP 클라이언트가 연결을 다시 쓰도록 keep-alive로 답한다
    protocol_version = 'HTTP/1.1'

    def log_message(self, format, *args):
        pass

    def send_json(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json;charset=UTF-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def read_body(self):
        # 우리 서버는 JSON 본문(이력 조회)을 chunked로 보낸다. 읽지 않고 두면 남은 조각을 같은 연결의
        # 다음 요청으로 읽어 400으로 끊고, 우리 서버는 그 요청을 응답 없음으로 본다
        if 'chunked' in self.headers.get('Transfer-Encoding', '').lower():
            return self.read_chunked_body()
        length = int(self.headers.get('Content-Length') or 0)
        return self.rfile.read(length).decode() if length else ''

    def read_chunked_body(self):
        """본문을 다 받기 전에 연결이 끊기면 None을 돌려준다."""
        chunks = []
        while True:
            line = self.rfile.readline()
            if not line.strip():
                return None
            size = int(line.split(b';', 1)[0].strip(), 16)
            if size == 0:
                # 마지막 조각 뒤의 trailer를 빈 줄까지 읽는다
                while self.rfile.readline() not in (b'\r\n', b'\n', b''):
                    pass
                return b''.join(chunks).decode()
            chunks.append(self.rfile.read(size))
            self.rfile.readline()

    def do_GET(self):
        if self.path == '/__stats':
            with lock:
                payload = dict(stats)
                payload['faults_config'] = dict(FAULTS)
                payload['faults_ever_on'] = faults_ever_on
            self.send_json(200, payload)
        elif self.path == '/__approved':
            # 승인한 결제의 결제 키. 측정 뒤 DB가 결제사 승인을 실패로 처리한 결제가 없는지 대조하는 데 쓴다
            with lock:
                keys = [p['merchantPayKey'] for p in payments.values()]
            self.send_json(200, keys)
        elif self.path == '/__cancels':
            # 실행한 취소와 그 시도 키. 같은 멱등키의 재요청(409)은 취소를 다시 실행하지 않으므로 없다.
            # 측정 뒤 한 환불에 취소가 두 번 나갔는지 환불 한 건씩 대조하는 데 쓴다
            with lock:
                cancels = [{'paymentId': payment_id,
                            'merchantPayTransactionKey': c['merchantPayTransactionKey'],
                            'amount': c['amount']}
                           for payment_id, p in payments.items() for c in p['cancels']]
            self.send_json(200, cancels)
        else:
            self.send_json(404, {'message': 'not found'})

    def change_fault(self, raw):
        global faults_ever_on
        try:
            request = json.loads(raw)
            with lock:
                endpoint, fault = changed_fault(request)
                FAULTS[endpoint] = fault
                faults_ever_on = faults_ever_on or is_faulty(fault)
                payload = dict(FAULTS)
        except ValueError as e:
            self.send_json(400, {'message': str(e)})
            return
        self.send_json(200, payload)

    def do_POST(self):
        raw = self.read_body()
        if raw is None:
            self.close_connection = True
            return
        if self.path == '/__fault':
            self.change_fault(raw)
            return
        if self.path == '/approve':
            endpoint = 'APPROVE'
            handle = lambda: approve(dict(urllib.parse.parse_qsl(raw)))
        elif self.path == '/cancel':
            endpoint = 'CANCEL'
            idempotency_key = self.headers.get('X-NaverPay-Idempotency-Key')
            handle = lambda: cancel(dict(urllib.parse.parse_qsl(raw)), idempotency_key)
        elif self.path.startswith('/history/'):
            endpoint = 'HISTORY'
            payment_id = urllib.parse.unquote(self.path[len('/history/'):])
            handle = lambda: history(payment_id)
        else:
            self.send_json(404, {'message': 'not found'})
            return

        fault = FAULTS[endpoint]
        delay_ms = random.uniform(fault['delay_ms'], max(fault['delay_ms'], fault['delay_max_ms']))
        if delay_ms:
            time.sleep(delay_ms / 1000)
        roll = random.random()
        if roll < fault['error_rate']:
            with lock:
                stats['faults'] += 1
            self.send_json(500, {'message': 'fake internal error'})
            return
        roll -= fault['error_rate']
        if roll < fault['fail_rate']:
            with lock:
                stats['faults'] += 1
            self.send_json(200, reply(fault['fail_code']))
            return
        roll -= fault['fail_rate']

        status, payload = handle()
        if roll < fault['hang_rate']:
            with lock:
                stats['faults'] += 1
            time.sleep(fault['hang_ms'] / 1000)
        self.send_json(status, payload)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 1024


if __name__ == '__main__':
    print(f'fake pg listening on 127.0.0.1:{PORT} faults={json.dumps(FAULTS)}', flush=True)
    Server(('127.0.0.1', PORT), Handler).serve_forever()
