// A small client for Kona's JSON API under /api/v1. Each page has a route there that serves
// exactly the record the page draws (kona.components.views.View), already formatted.

let base = '/api/v1';

export function configure(path) {
  base = `${path}/api/v1`;
}

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function get(path) {
  const response = await fetch(base + path, { cache: 'no-store' });
  const text = await response.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch (e) {
    // Not JSON: a proxy's error page, say. The status below says what went wrong.
  }
  if (!response.ok) {
    throw new ApiError(response.status, (json && (json.error || json.message)) || `Request failed (HTTP ${response.status}).`);
  }
  return json;
}

const query = (params) => new URLSearchParams(params).toString();

export const api = {
  overview: () => get('/overview'),
  rate: () => get('/rate'),
  queries: (after, limit) => get(`/queries?${query({ after, limit })}`),
  clients: () => get('/clients'),
  client: (address) => get(`/clients/${encodeURIComponent(address)}`),
  hosts: () => get('/hosts'),
  lookup: (name, type) => get(`/lookup?${query({ name, type })}`),
  config: () => get('/config'),
  diagnostics: () => get('/diagnostics'),
};

// Links that leave the app: the JSON itself.
export const links = {
  api: (path) => `${base}${path}`,
};
