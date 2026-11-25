// 트래픽 가정(load-test/README.md "트래픽 가정")의 조회 속도에서 GET /products가 어떻게 응답하는지 잰다.
import { fail } from 'k6';

import { arrival, listProducts, SUMMARY_TREND_STATS } from '../../lib/common.js';

export { browseWarmup, browseBase, browseDouble } from '../../lib/common.js';

export const options = {
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: {
    // 워밍업: JVM과 DB 버퍼를 데운다. 이 구간 수치는 보지 않는다.
    warmup: arrival('browseWarmup', 50, '0s', '30s', 2000, 200),
    base: arrival('browseBase', 1000, '30s', '1m', 2000, 200),
    double: arrival('browseDouble', 2000, '1m30s', '1m', 2000, 200),
  },
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
  },
};

export function setup() {
  if (listProducts().length === 0) {
    fail('상품이 없다. 측정용 DB에 load-test/seed/products.sql을 넣었는지 확인한다');
  }
}
