import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';

export const options = {
  vus: Number(__ENV.VUS || 100),
  duration: __ENV.DURATION || '1m',
  thresholds: { 'http_req_duration{name:cart-add}': ['p(95)<500'] },
};

export function setup() {
  const res = http.get(`${BASE}/api/products?page=0&size=1`);
  return { optionId: res.json('content.0.options.0.optionId') };
}

export default function (data) {
  const email = `loadtest${(__VU % 200) + 1}@stylehub-test.com`;
  const login = http.post(`${BASE}/api/auth/login`, JSON.stringify({ email, password: __ENV.PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } });
  const token = login.cookies.accessToken && login.cookies.accessToken[0].value;
  const res = http.post(`${BASE}/api/carts/items`, JSON.stringify({ optionId: data.optionId, quantity: 1 }), {
    headers: { 'Content-Type': 'application/json' },
    cookies: { accessToken: token },
    tags: { name: 'cart-add' },
  });
  check(res, { '담기 성공': (r) => r.status === 200 || r.status === 201 });
  sleep(1);
}
