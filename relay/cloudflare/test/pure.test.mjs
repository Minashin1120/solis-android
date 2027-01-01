import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {
  DEFAULTS,
  FORWARDED_HEADER_NAMES,
  MCP_PROTOCOL_VERSION,
  RATE_WINDOW_MS,
  base64ToBytes,
  buildRequestFrame,
  bytesToBase64,
  clientIpFromHeaders,
  consumeRequestWindow,
  filterForwardedHeaders,
  isAuthFailureLimited,
  isValidInstanceId,
  matchesSecretHash,
  normalizeResponseStatus,
  normalizeRetryAfterSec,
  normalizeSecretHash,
  parseRelayConfig,
  recordAuthFailureWindow,
  sha256Hex,
  timingSafeEqualBytes,
  utf8ByteLength,
} from '../src/pure.mjs';

const PHONE_SECRET = 'relay-phone-test-secret-do-not-log';
const AGENT_SECRET = 'relay-agent-test-secret-do-not-log';
const nodeSha256 = (value) => crypto.createHash('sha256').update(value, 'utf8').digest('hex');
const PHONE_HASH = nodeSha256(PHONE_SECRET);
const AGENT_HASH = nodeSha256(AGENT_SECRET);

test('sha256Hex matches Node crypto for standard vectors and UTF-8', () => {
  assert.equal(sha256Hex(''), 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855');
  assert.equal(sha256Hex('abc'), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.equal(sha256Hex(PHONE_SECRET), PHONE_HASH);
  assert.equal(sha256Hex('日本語のシークレット-12345'), nodeSha256('日本語のシークレット-12345'));
});

test('secret hash matching is role-bound, length-checked, and fail closed', () => {
  assert.equal(matchesSecretHash(PHONE_SECRET, PHONE_HASH), true);
  assert.equal(matchesSecretHash(PHONE_SECRET, PHONE_HASH.toUpperCase()), true);
  assert.equal(matchesSecretHash(AGENT_SECRET, PHONE_HASH), false);
  assert.equal(matchesSecretHash(PHONE_SECRET, AGENT_HASH), false);
  assert.equal(matchesSecretHash('short', PHONE_HASH), false);
  assert.equal(matchesSecretHash('x'.repeat(513), PHONE_HASH), false);
  assert.equal(matchesSecretHash(PHONE_SECRET, ''), false);
  assert.equal(matchesSecretHash(PHONE_SECRET, 'not-a-hash'), false);
  assert.equal(matchesSecretHash(PHONE_SECRET, undefined), false);
  assert.equal(matchesSecretHash(null, PHONE_HASH), false);
  assert.equal(normalizeSecretHash('f'.repeat(64)), 'f'.repeat(64));
  assert.equal(normalizeSecretHash('g'.repeat(64)), null);
  assert.equal(timingSafeEqualBytes(new Uint8Array([1, 2]), new Uint8Array([1, 2])), true);
  assert.equal(timingSafeEqualBytes(new Uint8Array([1, 2]), new Uint8Array([1, 3])), false);
  assert.equal(timingSafeEqualBytes(new Uint8Array([1, 2]), new Uint8Array([1])), false);
});

test('parseRelayConfig requires both valid hashes and normalizes optional instance id', () => {
  const missing = parseRelayConfig({});
  assert.equal(missing.ok, false);
  assert.equal(missing.phoneSecretHash, null);
  assert.equal(missing.agentSecretHash, null);

  assert.equal(parseRelayConfig({ RELAY_PHONE_SECRET_HASH: PHONE_HASH }).ok, false);
  assert.equal(parseRelayConfig({
    RELAY_PHONE_SECRET_HASH: PHONE_HASH,
    RELAY_AGENT_SECRET_HASH: 'bad',
  }).ok, false);
  assert.equal(parseRelayConfig({
    RELAY_PHONE_SECRET_HASH: PHONE_HASH,
    RELAY_AGENT_SECRET_HASH: PHONE_HASH,
  }).ok, false);
  assert.equal(parseRelayConfig({
    RELAY_PHONE_SECRET_HASH: PHONE_HASH,
    RELAY_AGENT_SECRET_HASH: PHONE_HASH.toUpperCase(),
  }).ok, false);

  const parsed = parseRelayConfig({
    RELAY_PHONE_SECRET_HASH: PHONE_HASH.toUpperCase(),
    RELAY_AGENT_SECRET_HASH: AGENT_HASH.toUpperCase(),
    RELAY_INSTANCE_ID: '  solis_inst_demo  ',
  });
  assert.equal(parsed.ok, true);
  assert.equal(parsed.phoneSecretHash, PHONE_HASH);
  assert.equal(parsed.agentSecretHash, AGENT_HASH);
  assert.equal(parsed.instanceId, 'solis_inst_demo');

  const noInstance = parseRelayConfig({
    RELAY_PHONE_SECRET_HASH: PHONE_HASH,
    RELAY_AGENT_SECRET_HASH: AGENT_HASH,
    RELAY_INSTANCE_ID: '   ',
  });
  assert.equal(noInstance.ok, true);
  assert.equal(noInstance.instanceId, null);
});

test('forwarded header allowlist drops cookies, auth, relay secret, origin, and arbitrary X-Solis headers', () => {
  const headers = new Headers({
    'Content-Type': 'application/json',
    'X-Solis-Instance-Id': 'solis_inst_demo',
    'X-Solis-Agent-Id': 'mcp_key_demo',
    'X-Solis-Timestamp': '1700000000',
    'X-Solis-Nonce': 'nonce-demo',
    'X-Solis-Signature': 'signature-demo',
    'X-Solis-Relay-Secret': AGENT_SECRET,
    'X-Solis-Extra': 'should-drop',
    'Cookie': 'session=secret',
    'Authorization': 'Bearer should-drop',
    'Origin': 'https://evil.example.com',
  });
  const forwarded = filterForwardedHeaders(headers);
  assert.deepEqual(Object.keys(forwarded).sort(), [...FORWARDED_HEADER_NAMES].sort());
  assert.equal(forwarded['content-type'], 'application/json');
  assert.equal(forwarded['x-solis-instance-id'], 'solis_inst_demo');
  assert.equal(forwarded['x-solis-agent-id'], 'mcp_key_demo');
  assert.equal(forwarded['x-solis-timestamp'], '1700000000');
  assert.equal(forwarded['x-solis-nonce'], 'nonce-demo');
  assert.equal(forwarded['x-solis-signature'], 'signature-demo');
  for (const dropped of [
    'x-solis-relay-secret',
    'x-solis-extra',
    'cookie',
    'authorization',
    'origin',
    'host',
  ]) {
    assert.equal(forwarded[dropped], undefined);
  }
});

test('request rate window allows up to limit and resets after the window', () => {
  const start = 1_000_000;
  let entry = null;
  for (let i = 0; i < 2; i += 1) {
    const result = consumeRequestWindow(entry, start + i, 2);
    assert.equal(result.allowed, true);
    entry = result.entry;
  }
  const limited = consumeRequestWindow(entry, start + 10, 2);
  assert.equal(limited.allowed, false);
  assert.equal(limited.entry.count, 3);

  const reset = consumeRequestWindow(limited.entry, start + RATE_WINDOW_MS, 2);
  assert.equal(reset.allowed, true);
  assert.deepEqual(reset.entry, { start: start + RATE_WINDOW_MS, count: 1 });
});

test('auth failure window limits repeated failures, caps count, and expires', () => {
  const start = 2_000_000;
  let entry = null;
  assert.equal(isAuthFailureLimited(entry, start, 2), false);

  entry = recordAuthFailureWindow(entry, start, 2);
  assert.equal(entry.count, 1);
  assert.equal(isAuthFailureLimited(entry, start + 1, 2), false);

  entry = recordAuthFailureWindow(entry, start + 2, 2);
  assert.equal(entry.count, 2);
  assert.equal(isAuthFailureLimited(entry, start + 3, 2), true);

  entry = recordAuthFailureWindow(entry, start + 4, 2);
  assert.equal(entry.count, 3);
  entry = recordAuthFailureWindow(entry, start + 5, 2);
  assert.equal(entry.count, 3);

  // A full failure bucket does not make a correct secret invalid.
  assert.equal(matchesSecretHash(PHONE_SECRET, PHONE_HASH), true);

  assert.equal(isAuthFailureLimited(entry, start + RATE_WINDOW_MS, 2), false);
  const next = recordAuthFailureWindow(entry, start + RATE_WINDOW_MS, 2);
  assert.deepEqual(next, { start: start + RATE_WINDOW_MS, count: 1 });
});

test('clock rollback resets windows instead of blocking forever', () => {
  const entry = { start: 5_000_000, count: 100 };
  const requestResult = consumeRequestWindow(entry, 4_000_000, 2);
  assert.equal(requestResult.allowed, true);
  assert.deepEqual(requestResult.entry, { start: 4_000_000, count: 1 });
  assert.equal(isAuthFailureLimited(entry, 4_000_000, 2), false);
  assert.deepEqual(recordAuthFailureWindow(entry, 4_000_000, 2), { start: 4_000_000, count: 1 });
});

test('size limits and constants match the Node relay contract', () => {
  assert.equal(DEFAULTS.maxBodyBytes, 4 * 1024 * 1024);
  assert.equal(DEFAULTS.maxFrameBytes, 8 * 1024 * 1024);
  assert.equal(DEFAULTS.preHelloMaxFrameBytes, 16 * 1024);
  assert.equal(DEFAULTS.maxConcurrentPerInstance, 8);
  assert.equal(DEFAULTS.responseTimeoutMs, 30_000);
  assert.equal(DEFAULTS.helloTimeoutMs, 10_000);
  assert.equal(DEFAULTS.maxConnections, 64);
  assert.equal(DEFAULTS.maxConnectionsPerIp, 8);
  assert.equal(DEFAULTS.authFailureLimitPerMin, 10);
  assert.equal(DEFAULTS.maxRequestsPerMinPerIp, 120);
  assert.equal(DEFAULTS.minSecretLength, 16);
  assert.equal(DEFAULTS.maxSecretLength, 512);
  assert.equal(DEFAULTS.maxInstanceIdLength, 128);
  assert.equal(MCP_PROTOCOL_VERSION, '2026-07-28');
});

test('hello size guard measures UTF-8 bytes, not JavaScript string length', () => {
  const boundary = 'a'.repeat(DEFAULTS.preHelloMaxFrameBytes);
  assert.equal(utf8ByteLength(boundary), DEFAULTS.preHelloMaxFrameBytes);
  // Three-byte characters push the encoded frame over the 16 KiB cap.
  const multibyte = 'あ'.repeat(Math.floor(DEFAULTS.preHelloMaxFrameBytes / 3) + 1);
  assert.ok(multibyte.length < DEFAULTS.preHelloMaxFrameBytes);
  assert.ok(utf8ByteLength(multibyte) > DEFAULTS.preHelloMaxFrameBytes);
});

test('instance id validation rejects empty, long, and control-character values', () => {
  assert.equal(isValidInstanceId('solis_inst_demo'), true);
  assert.equal(isValidInstanceId(''), false);
  assert.equal(isValidInstanceId('a'.repeat(128)), true);
  assert.equal(isValidInstanceId('a'.repeat(129)), false);
  assert.equal(isValidInstanceId('solis\ninst'), false);
  assert.equal(isValidInstanceId('solis\u007finst'), false);
  assert.equal(isValidInstanceId(null), false);
});

test('client IP comes only from CF-Connecting-IP', () => {
  assert.equal(clientIpFromHeaders(new Headers({
    'CF-Connecting-IP': '203.0.113.7',
    'X-Forwarded-For': '198.51.100.1',
  })), '203.0.113.7');
  assert.equal(clientIpFromHeaders(new Headers()), 'unknown');
});

test('base64 helpers are byte-exact for binary bodies and reject invalid input', () => {
  const bytes = new Uint8Array([0x7b, 0x22, 0x78, 0x22, 0x3a, 0xff, 0x00, 0x80, 0x7d]);
  const encoded = bytesToBase64(bytes);
  assert.deepEqual(base64ToBytes(encoded), bytes);
  assert.throws(() => base64ToBytes('not***base64'));

  const frame = buildRequestFrame('req-1', { 'content-type': 'application/json' }, bytes);
  const parsed = JSON.parse(frame);
  assert.equal(parsed.type, 'request');
  assert.equal(parsed.id, 'req-1');
  assert.equal(parsed.headers['content-type'], 'application/json');
  assert.deepEqual(base64ToBytes(parsed.bodyBase64), bytes);
});

test('response status normalization defaults to 502 outside HTTP status range', () => {
  assert.equal(normalizeResponseStatus(200), 200);
  assert.equal(normalizeResponseStatus(404), 404);
  assert.equal(normalizeResponseStatus(599), 599);
  assert.equal(normalizeResponseStatus(99), 502);
  assert.equal(normalizeResponseStatus(600), 502);
  assert.equal(normalizeResponseStatus('200'), 502);
  assert.equal(normalizeResponseStatus(null), 502);
});

test('retry-after normalization only forwards bounded integers on 429', () => {
  assert.equal(normalizeRetryAfterSec(600, 429), 600);
  assert.equal(normalizeRetryAfterSec(1, 429), 1);
  assert.equal(normalizeRetryAfterSec(3600, 429), 3600);
  assert.equal(normalizeRetryAfterSec(0, 429), null);
  assert.equal(normalizeRetryAfterSec(3601, 429), null);
  assert.equal(normalizeRetryAfterSec(1.5, 429), null);
  assert.equal(normalizeRetryAfterSec('600', 429), null);
  assert.equal(normalizeRetryAfterSec(600, 200), null);
  assert.equal(normalizeRetryAfterSec(undefined, 429), null);
});
