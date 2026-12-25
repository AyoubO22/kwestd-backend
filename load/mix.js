// Reads and writes in roughly the proportions of a social app. Raise the rate limits first, see the README.
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE || 'http://localhost:8080';
const PLAYERS = 50;
const GAMES = ['Portal 2', 'Half-Life 2', 'Terraria', 'Left 4 Dead 2', 'BioShock Infinite', 'Borderlands 2', 'XCOM: Enemy Unknown', 'FTL: Faster Than Light'];

export const options = {
  scenarios: { mix: { executor: 'constant-vus', vus: Number(__ENV.VUS || 50), duration: __ENV.DURATION || '40s' } },
  thresholds: {
    checks: ['rate>0.999'],
    'http_req_duration{name:feed}': ['p(95)<200'],
    'http_req_duration{name:recommendations}': ['p(95)<300'],
    'http_req_duration{name:trending}': ['p(95)<200'],
    'http_req_duration{name:publish}': ['p(95)<200'],
  },
};

function params(token, name) {
  return { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` }, tags: { name } };
}

export function setup() {
  const run = Date.now().toString(36);
  const players = [];
  for (let n = 0; n < PLAYERS; n++) {
    const username = `k6_${run}_${n}`;
    const response = http.post(`${BASE}/api/v1/auth/register`,
      JSON.stringify({ email: `${username}@example.com`, username, password: 'load testing only' }), params('', 'setup'));
    if (response.status !== 201) throw new Error(`Registration failed: ${response.status} ${response.body}`);
    players.push({ username, token: response.json('access_token') });
  }
  players.forEach((player, n) => {
    const upsert = [0, 1, 2, 3, 4].map((k) => ({
      game_id: `00000000-0000-4000-8000-${String(k).padStart(12, '0')}`,
      title: GAMES[(n + k) % GAMES.length], status: 'completed', rating: 4.5, play_minutes: 600,
    }));
    http.post(`${BASE}/api/v1/library/sync`, JSON.stringify({ upsert }), params(player.token, 'setup'));
    for (let k = 1; k <= 20; k++) {
      http.put(`${BASE}/api/v1/players/${players[(n + k) % PLAYERS].username}/follow`, null, params(player.token, 'setup'));
    }
  });
  return players;
}

export default function (players) {
  const player = players[Math.floor(Math.random() * players.length)];
  const dice = Math.random();
  if (dice < 0.6) {
    check(http.get(`${BASE}/api/v1/feed`, params(player.token, 'feed')), { 'feed 200': (r) => r.status === 200 });
  } else if (dice < 0.8) {
    check(http.get(`${BASE}/api/v1/me/recommendations`, params(player.token, 'recommendations')),
      { 'collaborative': (r) => r.status === 200 && r.json('strategy') === 'COLLABORATIVE' });
  } else if (dice < 0.9) {
    check(http.get(`${BASE}/api/v1/games/trending`, params(player.token, 'trending')), { 'trending 200': (r) => r.status === 200 });
  } else {
    const body = JSON.stringify({ kind: 'rated', game_title: GAMES[Math.floor(Math.random() * GAMES.length)], rating: 4 });
    check(http.post(`${BASE}/api/v1/activities`, body, params(player.token, 'publish')), { 'published': (r) => r.status === 201 });
  }
}
