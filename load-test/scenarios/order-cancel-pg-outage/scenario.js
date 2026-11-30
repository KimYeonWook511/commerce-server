// 결제사가 3분 동안 승인·취소에 답하지 않는 사이 결제 완료 주문의 취소가 몰릴 때 결제와 무관한 API가 어떻게
// 응답하는지 잰다. 흐름·조회·구간은 payment-pg-outage와 같고(lib/pg-outage.js), 장애 동안 준비 주문의 취소를 더한다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

import { SUMMARY_TREND_STATS } from '../../lib/common.js';
import { cancelOrder, fakePaymentId, newStepTrends, request, setupCartPayment } from '../../lib/payment.js';
import {
  FAULT_END,
  FAULT_START,
  outageBrowse,
  outageFlow,
  outageScenarios,
  STAGES,
  stageAt,
  switchFault,
} from '../../lib/pg-outage.js';

const CANCEL_RATE = 20;
// 장애 동안 초당 CANCEL_RATE건을 주문 하나에 한 번씩 취소할 만큼 준비한다.
const PAID_ORDER_COUNT = (CANCEL_RATE * (FAULT_END - FAULT_START)) / 1000;
const PREPARE_BATCH = 50;

const trends = newStepTrends(['paid_order_cancel'], STAGES);
const cancelRefundCompleted = new Counter('paid_order_cancel_completed');
const cancelRefundInProgress = new Counter('paid_order_cancel_in_progress');

export const options = {
  setupTimeout: '15m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  // 준비 주문을 묶어 보낼 때 한 묶음을 한꺼번에 보낸다. 기본값(호스트당 6)이면 묶어도 준비가 빨라지지 않는다.
  batch: PREPARE_BATCH,
  batchPerHost: PREPARE_BATCH,
  scenarios: Object.assign(outageScenarios(), {
    paid_order_cancel: {
      executor: 'constant-arrival-rate',
      exec: 'cancelPaidOrder',
      rate: CANCEL_RATE,
      timeUnit: '1s',
      startTime: `${FAULT_START / 1000}s`,
      duration: `${(FAULT_END - FAULT_START) / 1000}s`,
      preAllocatedVUs: 100,
      maxVUs: 2000,
    },
  }),
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    payment_approved: ['count>0'],
  },
};

function json(res, path) {
  try {
    return res.json(path);
  } catch (e) {
    return null;
  }
}

// 묶음 하나의 요청을 함께 보내고, 기대한 상태 코드로 답한 것만 다음 단계로 넘긴다.
function sendBatch(items, toRequest, expectedStatus, step, failures) {
  const responses = http.batch(items.map(toRequest));
  const passed = [];
  responses.forEach((res, k) => {
    if (res.status === expectedStatus) {
      passed.push([items[k], res]);
    } else {
      failures[step] = (failures[step] || 0) + 1;
      if (failures[step] <= 3) {
        console.warn(`준비 주문 ${step} 실패 status=${res.status} code=${json(res, 'code')}`);
      }
    }
  });
  return passed;
}

// 결제 완료 주문을 실제 결제 흐름(장바구니 담기 → 주문 → 결제 시작 → 승인)으로 만든다. 가짜 결제사가 승인한 결제를
// 메모리에 기억해야 취소를 받으므로 DB 시드로 넣지 않는다. 장애 동안 만들면 결제가 끝나지 않아 측정 전에 만든다.
function preparePaidOrders(data) {
  const paidOrders = [];
  const failures = {};
  for (let start = 0; start < PAID_ORDER_COUNT; start += PREPARE_BATCH) {
    // 한 묶음 안에서는 회원이 겹치지 않게 해 같은 회원의 장바구니에 요청이 동시에 들어가지 않게 한다.
    let items = [];
    for (let j = start; j < Math.min(start + PREPARE_BATCH, PAID_ORDER_COUNT); j++) {
      items.push({
        j,
        memberIndex: j % data.members.length,
        member: data.members[j % data.members.length],
        productId: data.products[j % data.products.length],
      });
    }

    items = sendBatch(items, (o) => request('POST', '/cart/items', { productId: o.productId, quantity: 1 }, o.member),
      201, 'cart_add', failures).map(([o]) => o);

    items = sendBatch(items, (o) => request('POST', '/orders', { items: [{ productId: o.productId, quantity: 1 }] },
      o.member, `o-prep-${o.j}`), 201, 'order_create', failures)
      .map(([o, res]) => Object.assign(o, { orderId: json(res, 'data.orderId') }));

    items = sendBatch(items, (o) => request('POST', '/payments', { orderId: o.orderId, provider: 'NAVERPAY' },
      o.member, `p-prep-${o.j}`), 200, 'payment_start', failures)
      .map(([o, res]) => Object.assign(o, {
        merchantPayKey: json(res, 'data.merchantPayKey'),
        amount: json(res, 'data.totalPayAmount'),
      }));

    items = sendBatch(items, (o) => request('POST', '/payments/naverpay/approve',
      { merchantPayKey: o.merchantPayKey, paymentId: fakePaymentId(o.merchantPayKey, o.amount, o.member) },
      o.member), 200, 'payment_approve', failures).map(([o]) => o);

    for (const o of items) {
      paidOrders.push({ orderId: o.orderId, memberIndex: o.memberIndex });
    }
  }

  // 모자란 채로 재면 장애 뒤쪽에 취소할 주문이 없어 취소가 몰린 경우를 재지 못한다.
  if (paidOrders.length < PAID_ORDER_COUNT) {
    fail(`준비 주문이 ${PAID_ORDER_COUNT}건 중 ${paidOrders.length}건만 결제를 마쳤다. 실패한 단계: ${JSON.stringify(failures)}`);
  }
  console.info(`준비 주문 ${paidOrders.length}건이 결제를 마쳤다`);
  return paidOrders;
}

export function setup() {
  const data = setupCartPayment();
  data.paidOrders = preparePaidOrders(data);
  return data;
}

export function flow(data) {
  outageFlow(data);
}

export function browse() {
  outageBrowse();
}

export function faultSwitch() {
  switchFault(['APPROVE', 'CANCEL'], '승인·취소');
}

// 취소 성공이면 환불 진행 상태가 COMPLETED나 IN_PROGRESS다. 결제사가 답하지 않아도 취소 접수는 무르지 않는다.
function cancelled(res) {
  return res.status === 200 && ['COMPLETED', 'IN_PROGRESS'].includes(json(res, 'data.refundStatus'));
}

// 준비 주문을 하나씩 한 번만 취소한다. 같은 주문을 다시 취소하면 앞 결과를 돌려주는 재요청이라 결제사를 부르지 않는다.
export function cancelPaidOrder(data) {
  const order = data.paidOrders[exec.scenario.iterationInTest];
  if (!order) return;
  const member = data.members[order.memberIndex];
  const stage = (sentAt) => stageAt(sentAt, FAULT_START);
  const res = cancelOrder(trends, 'paid_order_cancel', stage, member, order.orderId, `pc-${order.orderId}`, cancelled);
  if (res) {
    (res.json('data.refundStatus') === 'COMPLETED' ? cancelRefundCompleted : cancelRefundInProgress).add(1);
  }
}
