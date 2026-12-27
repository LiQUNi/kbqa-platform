import http from 'k6/http';
import { check } from 'k6';
import { SharedArray } from 'k6/data';

// S7-B 固定负载脚本（D-08 冻结）：只读固定 10 题，不落盘任何凭据；结果由测试侧解析 k6 JSON 原始样本重算分位。
const questions = new SharedArray('questions', function () {
  return JSON.parse(open('./questions-s7.json'));
});

const scenarioKind = __ENV.SCENARIO || 'search';
const baseUrl = __ENV.BASE_URL;
const apiKey = __ENV.API_KEY;
const token = __ENV.TOKEN;
const spaceId = __ENV.SPACE_ID;
const vus = parseInt(__ENV.CONCURRENCY || '1', 10);
const warmup = __ENV.WARMUP || '2s';
const steady = __ENV.STEADY || '20s';

export const options = {
  scenarios: {
    load: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: warmup, target: vus },
        { duration: steady, target: vus },
      ],
      gracefulRampDown: '2s',
    },
  },
  discardResponseBodies: true,
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(50)', 'p(95)', 'p(99)'],
};

export default function () {
  const idx = (__VU * 7 + __ITER) % questions.length;
  const item = questions[idx];
  const headers = {
    'X-API-Key': apiKey,
    'Authorization': 'Bearer ' + token,
    'X-Request-Id': 'k6-' + scenarioKind + '-' + __VU + '-' + __ITER + '-' + Date.now(),
  };
  let res;
  if (scenarioKind === 'search') {
    const url = baseUrl + '/api/kb/spaces/' + spaceId + '/search?query='
      + encodeURIComponent(item.question) + '&topK=5';
    res = http.get(url, { headers: headers, tags: { kind: 'search', question_id: item.id } });
  } else {
    headers['Content-Type'] = 'application/json';
    const payload = JSON.stringify({
      question: item.question,
      conversationId: 'k6-' + __VU + '-' + __ITER + '-' + Date.now() + '-' + Math.floor(Math.random() * 1000000000),
    });
    const url = baseUrl + '/api/kb/spaces/' + spaceId + '/ask';
    res = http.post(url, payload, { headers: headers, tags: { kind: 'ask', question_id: item.id } });
  }
  check(res, { 'status is 200': (r) => r.status === 200 });
}
