import axios from 'axios';

const api = axios.create({
  baseURL: '/api',
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
});

/**
 * Generates a unique UUID v4 idempotency key once per user intent.
 */
export function createIdempotencyKey() {
  return crypto.randomUUID();
}

/**
 * Normalizes backend error responses:
 * - 429 JSON `{ error }`
 * - 400 / 404 / 409 plain-text strings
 * - Generic network/timeout errors
 */
export function extractApiError(err) {
  if (!err) return 'An unexpected error occurred.';

  const res = err.response;
  if (!res) {
    return err.message || 'Network error. Please check your connection.';
  }

  const { status, data } = res;

  if (status === 429) {
    if (data && typeof data === 'object' && data.error) {
      return data.error;
    }
    if (typeof data === 'string' && data.trim()) {
      try {
        const parsed = JSON.parse(data);
        if (parsed?.error) return parsed.error;
      } catch {
        return data.trim();
      }
    }
    return 'Rate limit exceeded. Please retry later.';
  }

  if (status === 400 || status === 404 || status === 409) {
    if (typeof data === 'string' && data.trim()) {
      return data.trim();
    }
    if (data && typeof data === 'object') {
      return data.error || data.message || `Request failed (${status}).`;
    }
    if (status === 409) return 'Request conflict. Please retry.';
    if (status === 404) return 'Resource not found.';
    return 'Invalid request.';
  }

  if (data && typeof data === 'object') {
    return data.error || data.message || err.message || `Request failed (${status}).`;
  }
  if (typeof data === 'string' && data.trim()) {
    return data.trim();
  }

  return err.message || `Request failed (${status}).`;
}

// --- Session & Wallet ---

export async function createSession() {
  const res = await api.post('/sessions');
  return res.data;
}

export async function getBalance() {
  const res = await api.get('/wallet/balance');
  return res.data;
}

export async function postWalletTransaction(
  { type, amount, idempotencyKey },
  headerIdempotencyKey
) {
  const key = headerIdempotencyKey || idempotencyKey || createIdempotencyKey();
  const res = await api.post(
    '/wallet/transactions',
    {
      type,
      amount,
      idempotencyKey: key,
    },
    {
      headers: {
        'Idempotency-Key': key,
      },
    }
  );
  return res.data;
}

// --- Dice ---

export async function placeDiceBet(
  payload,
  idempotencyKey = createIdempotencyKey()
) {
  const res = await api.post('/games/dice/bet', payload, {
    headers: {
      'Idempotency-Key': idempotencyKey,
    },
  });
  return res.data;
}

export async function getDiceHistory(params = { page: 0, size: 20 }) {
  const res = await api.get('/games/dice/history', { params });
  return res.data;
}

// --- Blackjack ---

export async function startBlackjackRound(
  payload,
  idempotencyKey = createIdempotencyKey()
) {
  const res = await api.post('/games/blackjack/rounds', payload, {
    headers: {
      'Idempotency-Key': idempotencyKey,
    },
  });
  return res.data;
}

export async function performBlackjackAction(
  roundId,
  action,
  idempotencyKey = createIdempotencyKey()
) {
  const res = await api.post(
    `/games/blackjack/rounds/${roundId}/actions`,
    { action },
    {
      headers: {
        'Idempotency-Key': idempotencyKey,
      },
    }
  );
  return res.data;
}

export async function getActiveBlackjackRound() {
  const res = await api.get('/games/blackjack/rounds/active');
  return res.status === 204 ? null : res.data;
}

export async function getBlackjackHistory(params = { page: 0, size: 20 }) {
  const res = await api.get('/games/blackjack/history', { params });
  return res.data;
}

// --- Provably Fair ---

export async function getActiveSeed() {
  const res = await api.get('/fairness/seeds/active');
  return res.data;
}

export async function rotateSeed(payload = {}) {
  const res = await api.post('/fairness/seeds/rotate', payload);
  return res.data;
}

export async function updateClientSeed(clientSeed) {
  const res = await api.put('/fairness/seeds/client', { clientSeed });
  return res.data;
}

export async function verifyFairness(params) {
  const res = await api.get('/fairness/verify', { params });
  return res.data;
}

// --- Stats, Leaderboard & Audit ---

export async function getMyStats() {
  const res = await api.get('/stats/me');
  return res.data;
}

export async function getLeaderboard(
  params = { metric: 'NET_PROFIT', limit: 10 }
) {
  const res = await api.get('/leaderboard', { params });
  return res.data;
}

export async function getAuditTrail(params = { page: 0, size: 20 }) {
  const res = await api.get('/audit/events', { params });
  return res.data;
}

export default api;
