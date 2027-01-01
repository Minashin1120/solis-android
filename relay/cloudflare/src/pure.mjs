// Pure protocol, sizing, hashing, header-filtering, and rate-window helpers
// shared by the Cloudflare Workers relay and its Node-based unit tests.
// No Cloudflare-only APIs are imported here so `node --test` can run offline.

export const MCP_PROTOCOL_VERSION = '2026-07-28';
export const RELAY_OBJECT_NAME = 'solis-relay';

export const DEFAULTS = Object.freeze({
  maxBodyBytes: 4 * 1024 * 1024,
  maxFrameBytes: 8 * 1024 * 1024,
  preHelloMaxFrameBytes: 16 * 1024,
  maxRequestsPerMinPerIp: 120,
  authFailureLimitPerMin: 10,
  maxConcurrentPerInstance: 8,
  responseTimeoutMs: 30_000,
  maxConnections: 64,
  maxConnectionsPerIp: 8,
  helloTimeoutMs: 10_000,
  minSecretLength: 16,
  maxSecretLength: 512,
  maxInstanceIdLength: 128,
});

export const RATE_WINDOW_MS = 60_000;

export const FORWARDED_HEADER_NAMES = Object.freeze(new Set([
  'content-type',
  'x-solis-instance-id',
  'x-solis-agent-id',
  'x-solis-timestamp',
  'x-solis-nonce',
  'x-solis-signature',
]));

const textEncoder = new TextEncoder();

export function utf8ByteLength(value) {
  return textEncoder.encode(String(value ?? '')).length;
}

// ---- SHA-256 (synchronous, dependency-free, works in Workers and Node) ----

const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

function rotr(value, bits) {
  return ((value >>> bits) | (value << (32 - bits))) >>> 0;
}

export function sha256Bytes(input) {
  const bytes = input instanceof Uint8Array ? input : new Uint8Array(input);
  const bitLength = bytes.length * 8;
  const paddedLength = ((bytes.length + 9 + 63) >> 6) << 6;
  const padded = new Uint8Array(paddedLength);
  padded.set(bytes);
  padded[bytes.length] = 0x80;
  const view = new DataView(padded.buffer);
  view.setUint32(paddedLength - 8, Math.floor(bitLength / 0x100000000), false);
  view.setUint32(paddedLength - 4, bitLength >>> 0, false);

  let h0 = 0x6a09e667;
  let h1 = 0xbb67ae85;
  let h2 = 0x3c6ef372;
  let h3 = 0xa54ff53a;
  let h4 = 0x510e527f;
  let h5 = 0x9b05688c;
  let h6 = 0x1f83d9ab;
  let h7 = 0x5be0cd19;
  const w = new Uint32Array(64);

  for (let offset = 0; offset < paddedLength; offset += 64) {
    for (let i = 0; i < 16; i += 1) {
      w[i] = view.getUint32(offset + i * 4, false);
    }
    for (let i = 16; i < 64; i += 1) {
      const s0 = (rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3)) >>> 0;
      const s1 = (rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10)) >>> 0;
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
    }
    let a = h0;
    let b = h1;
    let c = h2;
    let d = h3;
    let e = h4;
    let f = h5;
    let g = h6;
    let h = h7;
    for (let i = 0; i < 64; i += 1) {
      const s1 = (rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) >>> 0;
      const ch = ((e & f) ^ (~e & g)) >>> 0;
      const temp1 = (h + s1 + ch + SHA256_K[i] + w[i]) >>> 0;
      const s0 = (rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) >>> 0;
      const maj = ((a & b) ^ (a & c) ^ (b & c)) >>> 0;
      const temp2 = (s0 + maj) >>> 0;
      h = g;
      g = f;
      f = e;
      e = (d + temp1) >>> 0;
      d = c;
      c = b;
      b = a;
      a = (temp1 + temp2) >>> 0;
    }
    h0 = (h0 + a) >>> 0;
    h1 = (h1 + b) >>> 0;
    h2 = (h2 + c) >>> 0;
    h3 = (h3 + d) >>> 0;
    h4 = (h4 + e) >>> 0;
    h5 = (h5 + f) >>> 0;
    h6 = (h6 + g) >>> 0;
    h7 = (h7 + h) >>> 0;
  }

  const out = new Uint8Array(32);
  const outView = new DataView(out.buffer);
  outView.setUint32(0, h0, false);
  outView.setUint32(4, h1, false);
  outView.setUint32(8, h2, false);
  outView.setUint32(12, h3, false);
  outView.setUint32(16, h4, false);
  outView.setUint32(20, h5, false);
  outView.setUint32(24, h6, false);
  outView.setUint32(28, h7, false);
  return out;
}

export function bytesToHex(bytes) {
  let hex = '';
  for (let i = 0; i < bytes.length; i += 1) {
    hex += bytes[i].toString(16).padStart(2, '0');
  }
  return hex;
}

export function hexToBytes(hex) {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i += 1) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

export function sha256Hex(value) {
  return bytesToHex(sha256Bytes(textEncoder.encode(String(value ?? ''))));
}

export function normalizeSecretHash(value) {
  if (typeof value !== 'string' || !/^[0-9a-fA-F]{64}$/.test(value)) return null;
  return value.toLowerCase();
}

export function timingSafeEqualBytes(a, b) {
  if (!(a instanceof Uint8Array) || !(b instanceof Uint8Array) || a.length !== b.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < a.length; i += 1) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

export function matchesSecretHash(candidate, expectedHashHex) {
  const expectedHex = normalizeSecretHash(expectedHashHex);
  if (!expectedHex) return false;
  if (
    typeof candidate !== 'string' ||
    candidate.length < DEFAULTS.minSecretLength ||
    candidate.length > DEFAULTS.maxSecretLength
  ) {
    return false;
  }
  const provided = sha256Bytes(textEncoder.encode(candidate));
  return timingSafeEqualBytes(provided, hexToBytes(expectedHex));
}

export function parseRelayConfig(env = {}) {
  const phoneSecretHash = normalizeSecretHash(env.RELAY_PHONE_SECRET_HASH);
  const agentSecretHash = normalizeSecretHash(env.RELAY_AGENT_SECRET_HASH);
  if (!phoneSecretHash || !agentSecretHash || phoneSecretHash === agentSecretHash) {
    return {
      ok: false,
      phoneSecretHash: null,
      agentSecretHash: null,
      instanceId: null,
    };
  }
  const rawInstance = env.RELAY_INSTANCE_ID;
  const instanceId = typeof rawInstance === 'string' && rawInstance.trim()
    ? rawInstance.trim()
    : null;
  return {
    ok: true,
    phoneSecretHash,
    agentSecretHash,
    instanceId,
  };
}

export function isValidInstanceId(value, maxLength = DEFAULTS.maxInstanceIdLength) {
  return (
    typeof value === 'string' &&
    value.length > 0 &&
    value.length <= maxLength &&
    !/[\u0000-\u001f\u007f]/.test(value)
  );
}

export function clientIpFromHeaders(headers) {
  const value = typeof headers?.get === 'function'
    ? headers.get('cf-connecting-ip')
    : headers?.['cf-connecting-ip'];
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (trimmed.length > 0 && trimmed.length <= 128) return trimmed;
  }
  return 'unknown';
}

export function filterForwardedHeaders(headers) {
  const out = {};
  const entries = typeof headers?.entries === 'function' ? headers.entries() : (headers ?? []);
  for (const [name, value] of entries) {
    const lower = String(name).toLowerCase();
    if (!FORWARDED_HEADER_NAMES.has(lower)) continue;
    if (value === undefined || value === null) continue;
    out[lower] = Array.isArray(value) ? value.join(', ') : String(value);
  }
  return out;
}

export function consumeRequestWindow(entry, now, limit, windowMs = RATE_WINDOW_MS) {
  let start = entry?.start;
  let count = entry?.count;
  if (
    !Number.isFinite(start) ||
    !Number.isFinite(count) ||
    now - start >= windowMs ||
    now < start
  ) {
    start = now;
    count = 0;
  }
  count += 1;
  return {
    allowed: count <= limit,
    entry: { start, count },
  };
}

export function isAuthFailureLimited(entry, now, limit, windowMs = RATE_WINDOW_MS) {
  if (!entry || !Number.isFinite(entry.start) || !Number.isFinite(entry.count)) return false;
  if (now - entry.start >= windowMs || now < entry.start) return false;
  return entry.count >= limit;
}

export function recordAuthFailureWindow(entry, now, limit, windowMs = RATE_WINDOW_MS) {
  let start = entry?.start;
  let count = entry?.count;
  if (
    !Number.isFinite(start) ||
    !Number.isFinite(count) ||
    now - start >= windowMs ||
    now < start
  ) {
    start = now;
    count = 0;
  }
  count = Math.min(count + 1, limit + 1);
  return { start, count };
}

export function normalizeResponseStatus(status) {
  return Number.isInteger(status) && status >= 100 && status <= 599 ? status : 502;
}

/** Phone-supplied 429 lockout hint; only a bounded integer is forwarded. */
export function normalizeRetryAfterSec(value, status) {
  return status === 429 && Number.isInteger(value) && value >= 1 && value <= 3600
    ? value
    : null;
}

export function bytesToBase64(bytes) {
  const chunkSize = 0x8000;
  let binary = '';
  for (let offset = 0; offset < bytes.length; offset += chunkSize) {
    const chunk = bytes.subarray(offset, Math.min(offset + chunkSize, bytes.length));
    binary += String.fromCharCode.apply(null, chunk);
  }
  return btoa(binary);
}

export function base64ToBytes(value) {
  if (typeof value !== 'string') throw new Error('Invalid base64');
  const binary = atob(value);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function buildRequestFrame(id, headers, bodyBytes) {
  return JSON.stringify({
    type: 'request',
    id,
    headers,
    bodyBase64: bytesToBase64(bodyBytes),
  });
}
