import http from 'k6/http';

export const options = { vus: 100, duration: '1m' };

export default function () {
  const login = http.post('http://localhost:8080/api/auth/login',
    JSON.stringify({ email: 'loadtest1@stylehub-test.com', password: 'Test1234!' }),
    { headers: { 'Content-Type': 'application/json' } });
  http.post('http://localhost:8080/api/carts/items', JSON.stringify({ optionId: 3, quantity: 1 }),
    { headers: { 'Content-Type': 'application/json' } });
}
