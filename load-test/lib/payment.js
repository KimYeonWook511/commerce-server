// 주문 뒤 결제를 마치는 흐름. 결제사는 load-test/fake-pg/의 가짜 결제사다. 결제를 쓰는 시나리오들이 함께 쓴다.
import http from 'k6/http';
import { Counter, Trend } from 'k6/metrics';

import { BASE_URL, logUnexpected, unexpectedResponses } from './common.js';

const STAGES = ['base', 'double'];
export const PAYMENT_STEPS = ['payment_start', 'payment_approve', 'order_get'];

const paymentApproved = new Counter('payment_approved');
const flowUnexpected = new Counter('flow_unexpected');

// 단계마다 구간별 응답 시간 metric을 만든다. k6 metric은 초기화 단계에서만 만들 수 있다.
export function newStepTrends(steps) {
  const trends = {};
  for (const step of steps) {
    for (const stage of STAGES) {
      trends[`${step}_${stage}`] = new Trend(`${step}_${stage}_duration`, true);
    }
  }
  return trends;
}

// name: 주문 번호가 들어간 주소를 한 이름으로 묶는다. 주소마다 따로 기록하면 시계열이 요청 수만큼 늘어난다.
export function call(method, path, body, member, idempotencyKey, name = path) {
  const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${member.token}` };
  if (idempotencyKey) {
    headers['Idempotency-Key'] = idempotencyKey;
  }
  const payload = body === null ? null : JSON.stringify(body);
  return http.request(method, `${BASE_URL}${path}`, payload, { headers, tags: { name } });
}

// 단계 하나의 응답을 판정하고 기록한다. 정상이 아니면 흐름을 멈추도록 false를 돌려준다.
export function record(trends, step, stage, res, expectedStatus) {
  const bad = res.status !== expectedStatus;
  unexpectedResponses.add(bad);
  if (bad) {
    flowUnexpected.add(1, { step });
    logUnexpected(res);
    return false;
  }
  if (stage) {
    trends[`${step}_${stage}`].add(res.timings.duration);
  }
  return true;
}

// 결제 시작 → 결제창 인증(가짜) → 승인 → 주문 조회. 끝까지 정상이면 true를 돌려준다.
export function pay(trends, member, orderId, key, stage) {
  let res = call('POST', '/payments', { orderId, provider: 'NAVERPAY' }, member, `p-${key}`);
  if (!record(trends, 'payment_start', stage, res, 200)) return false;
  const merchantPayKey = res.json('data.merchantPayKey');
  const amount = res.json('data.totalPayAmount');

  // 결제창 인증을 건너뛴다. 가짜 결제사는 결제 번호에 담긴 결제 키·금액·회원으로 승인에 답한다.
  const paymentId = `FAKE.${merchantPayKey}.${amount}.${member.id}`;
  res = call('POST', '/payments/naverpay/approve', { merchantPayKey, paymentId }, member);
  if (!record(trends, 'payment_approve', stage, res, 200)) return false;
  paymentApproved.add(1);

  res = call('GET', `/orders/${orderId}`, null, member, null, '/orders/{orderId}');
  return record(trends, 'order_get', stage, res, 200);
}
