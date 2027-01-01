import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createRelayServer, configFromEnv } from '../server.mjs';
import WebSocket from 'ws';

const PHONE_SECRET = 'relay-phone-test-secret-do-not-log';
const AGENT_SECRET = 'relay-agent-test-secret-do-not-log';
const PHONE_SECRET_HASH = crypto.createHash('sha256').update(PHONE_SECRET, 'utf8').digest('hex');
const AGENT_SECRET_HASH = crypto.createHash('sha256').update(AGENT_SECRET, 'utf8').digest('hex');
const INSTANCE = 'solis_inst_test_instance';

function startRelay(overrides = {}) {
  const logs = [];
  const relay = createRelayServer({
    port: 0,
    phoneSecretHash: PHONE_SECRET_HASH,
    agentSecretHash: AGENT_SECRET_HASH,
    logger: (entry) => logs.push(entry),
    ...overrides,
  });
  return relay.listen().then((port) => ({ relay, port, logs }));
}

function connectPhone(port, instanceId = INSTANCE, secret = PHONE_SECRET) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const timer = setTimeout(() => reject(new Error('phone connect timeout')), 5000);
    ws.on('open', () => {
      ws.send(JSON.stringify({ type: 'hello', instanceId, secret }));
    });
    ws.on('message', (data) => {
      const msg = JSON.parse(data.toString());
      if (msg.type === 'hello_ok') {
        clearTimeout(timer);
        resolve(ws);
      }
    });
    ws.on('error', (err) => {
      clearTimeout(timer);
      reject(err);
    });
    ws.on('close', (code) => {
      clearTimeout(timer);
      reject(new Error(`phone closed ${code}`));
    });
  });
}

function autoRespondPhone(phone) {
  phone.on('message', (data) => {
    const msg = JSON.parse(data.toString());
    if (msg.type === 'request') {
      phone.send(JSON.stringify({
        type: 'response',
        id: msg.id,
        status: 200,
        bodyBase64: Buffer.from('{}').toString('base64'),
      }));
    }
  });
}

function postMcp(port, body, headers = {}, instanceId = INSTANCE, secret = AGENT_SECRET) {
  return fetch(`http://127.0.0.1:${port}/mcp`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Solis-Relay-Secret': secret,
      'X-Solis-Instance-Id': instanceId,
      'X-Solis-Agent-Id': 'mcp_key_demo',
      'X-Solis-Timestamp': '1700000000',
      'X-Solis-Nonce': 'nonce-demo-12345',
      'X-Solis-Signature': 'signature-demo',
      'Cookie': 'session=secret',
      'Authorization': 'Bearer should-not-forward',
      ...headers,
    },
    body,
  });
}

function closedCode(ws) {
  return new Promise((resolve) => ws.on('close', (code) => resolve(code)));
}

test('health endpoint returns only status ok', async () => {
  const { relay, port } = await startRelay();
  try {
    const res = await fetch(`http://127.0.0.1:${port}/health`);
    assert.equal(res.status, 200);
    assert.equal(await res.text(), '{"status":"ok"}');
  } finally {
    await relay.close();
  }
});

test('rejects bad hello secret without blocking correct reconnect after auth failure limit', async () => {
  const { relay, port } = await startRelay({ authFailureLimitPerMin: 1 });
  try {
    const first = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const firstClosed = closedCode(first);
    first.on('open', () => {
      first.send(JSON.stringify({ type: 'hello', instanceId: INSTANCE, secret: 'wrong-secret' }));
    });
    assert.equal(await firstClosed, 4001);

    const second = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const secondClosed = closedCode(second);
    second.on('open', () => {
      second.send(JSON.stringify({ type: 'hello', instanceId: INSTANCE, secret: 'wrong-secret' }));
    });
    assert.equal(await secondClosed, 4029);

    // A correct phone secret still succeeds even though the failure bucket is full.
    const phone = await connectPhone(port);
    assert.equal(phone.readyState, WebSocket.OPEN);
    phone.terminate();

    // Agent secret must not authenticate the phone link.
    const wrongRole = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const wrongRoleClosed = closedCode(wrongRole);
    wrongRole.on('open', () => {
      wrongRole.send(JSON.stringify({ type: 'hello', instanceId: INSTANCE, secret: AGENT_SECRET }));
    });
    assert.equal(await wrongRoleClosed, 4001);
  } finally {
    await relay.close();
  }
});

test('correct agent secret succeeds after bad-secret auth failure limit', async () => {
  const { relay, port } = await startRelay({ authFailureLimitPerMin: 1 });
  const phone = await connectPhone(port);
  try {
    autoRespondPhone(phone);
    const firstBad = await postMcp(port, '{}', {}, INSTANCE, 'wrong-agent-secret-value');
    assert.equal(firstBad.status, 401);
    const secondBad = await postMcp(port, '{}', {}, INSTANCE, 'wrong-agent-secret-value');
    assert.equal(secondBad.status, 429);
    const good = await postMcp(port, '{}');
    assert.equal(good.status, 200);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('agent secret cannot take over the phone slot and phone secret cannot post as agent', async () => {
  const { relay, port } = await startRelay();
  const phone = await connectPhone(port);
  try {
    autoRespondPhone(phone);
    const hijack = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const hijackClosed = closedCode(hijack);
    hijack.on('open', () => {
      hijack.send(JSON.stringify({ type: 'hello', instanceId: INSTANCE, secret: AGENT_SECRET }));
    });
    assert.equal(await hijackClosed, 4001);
    assert.equal(phone.readyState, WebSocket.OPEN);

    const res = await postMcp(port, '{}');
    assert.equal(res.status, 200);
    const wrongSecret = await postMcp(port, '{}', {}, INSTANCE, PHONE_SECRET);
    assert.equal(wrongSecret.status, 401);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('forwards whitelisted headers and byte-exact body then returns response', async () => {
  const { relay, port, logs } = await startRelay();
  const phone = await connectPhone(port);
  try {
    const bodyBuffer = Buffer.from([0x7b, 0x22, 0x78, 0x22, 0x3a, 0xff, 0x00, 0x7d]);
    const phoneRequest = new Promise((resolve) => {
      phone.once('message', (data) => resolve(JSON.parse(data.toString())));
    });
    const httpPromise = postMcp(port, bodyBuffer);
    const frame = await phoneRequest;
    assert.equal(frame.type, 'request');
    assert.deepEqual(Buffer.from(frame.bodyBase64, 'base64'), bodyBuffer);
    assert.equal(frame.headers['x-solis-agent-id'], 'mcp_key_demo');
    assert.equal(frame.headers['x-solis-signature'], 'signature-demo');
    assert.equal(frame.headers['content-type'], 'application/json');
    assert.equal(frame.headers['x-solis-relay-secret'], undefined);
    assert.equal(frame.headers['origin'], undefined);
    assert.equal(frame.headers['cookie'], undefined);
    assert.equal(frame.headers['authorization'], undefined);
    assert.equal(frame.headers['x-solis-extra'], undefined);

    const responseBody = Buffer.from('{"jsonrpc":"2.0","id":1,"result":{}}', 'utf8');
    phone.send(JSON.stringify({
      type: 'response',
      id: frame.id,
      status: 200,
      bodyBase64: responseBody.toString('base64'),
    }));
    phone.send(JSON.stringify({ type: 'event', event: 'notification', count: 2 }));

    const res = await httpPromise;
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('mcp-protocol-version'), '2026-07-28');
    assert.deepEqual(Buffer.from(await res.arrayBuffer()), responseBody);

    const serializedLogs = JSON.stringify(logs);
    assert.equal(serializedLogs.includes(PHONE_SECRET), false);
    assert.equal(serializedLogs.includes(AGENT_SECRET), false);
    assert.equal(serializedLogs.includes('signature-demo'), false);
    assert.equal(serializedLogs.includes('nonce-demo-12345'), false);
    assert.equal(serializedLogs.includes('"x":'), false);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('forwards phone 429 retryAfterSec as Retry-After header', async () => {
  const { relay, port } = await startRelay();
  const phone = await connectPhone(port);
  try {
    phone.on('message', (data) => {
      const msg = JSON.parse(data.toString());
      if (msg.type === 'request') {
        phone.send(JSON.stringify({
          type: 'response',
          id: msg.id,
          status: 429,
          bodyBase64: Buffer.from('{"error":"locked out"}').toString('base64'),
          retryAfterSec: 600,
        }));
      }
    });
    const res = await postMcp(port, '{}');
    assert.equal(res.status, 429);
    assert.equal(res.headers.get('retry-after'), '600');
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('rejects agent requests carrying Origin with 403', async () => {
  const { relay, port, logs } = await startRelay();
  const phone = await connectPhone(port);
  try {
    let forwarded = false;
    phone.on('message', (data) => {
      const msg = JSON.parse(data.toString());
      if (msg.type === 'request') forwarded = true;
    });
    const res = await postMcp(port, '{}', { Origin: 'https://evil.example.com' });
    assert.equal(res.status, 403);
    await new Promise((resolve) => setTimeout(resolve, 50));
    assert.equal(forwarded, false);
    assert.equal(JSON.stringify(logs).includes('mcp_origin_denied'), true);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('rejects oversized request bodies with 413', async () => {
  const { relay, port } = await startRelay({ maxBodyBytes: 32 });
  const phone = await connectPhone(port);
  try {
    const res = await postMcp(port, 'x'.repeat(64));
    assert.equal(res.status, 413);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('rate limits agent requests per IP', async () => {
  const { relay, port } = await startRelay({ maxRequestsPerMinPerIp: 2 });
  const phone = await connectPhone(port);
  try {
    autoRespondPhone(phone);
    const first = await postMcp(port, '{}');
    assert.equal(first.status, 200);
    const second = await postMcp(port, '{}');
    assert.equal(second.status, 200);
    const third = await postMcp(port, '{}');
    assert.equal(third.status, 429);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('uses the configured rightmost X-Forwarded-For hop for client IP rate limiting', async () => {
  const { relay, port } = await startRelay({
    trustedProxyHops: 2,
    maxRequestsPerMinPerIp: 1,
  });
  const phone = await connectPhone(port);
  try {
    autoRespondPhone(phone);
    const first = await postMcp(port, '{}', {
      'X-Forwarded-For': '198.51.100.1, 203.0.113.10, 10.0.0.1',
    });
    assert.equal(first.status, 200);
    const second = await postMcp(port, '{}', {
      'X-Forwarded-For': '198.51.100.2, 203.0.113.11, 10.0.0.1',
    });
    assert.equal(second.status, 200);
    const spoofed = await postMcp(port, '{}', {
      'X-Forwarded-For': '1.1.1.1, 203.0.113.10, 10.0.0.1',
    });
    assert.equal(spoofed.status, 429);
  } finally {
    phone.terminate();
    await relay.close();
  }
});

test('rejects WebSocket upgrades on paths other than /relay', async () => {
  const { relay, port } = await startRelay();
  try {
    await assert.rejects(
      new Promise((resolve, reject) => {
        const ws = new WebSocket(`ws://127.0.0.1:${port}/not-relay`);
        ws.on('open', () => resolve(ws));
        ws.on('error', reject);
        ws.on('close', () => reject(new Error('closed')));
      }),
    );
  } finally {
    await relay.close();
  }
});

test('rejects oversized pre-hello frames', async () => {
  const { relay, port } = await startRelay({ preHelloMaxFrameBytes: 64 });
  try {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/relay`);
    const closed = closedCode(ws);
    ws.on('open', () => {
      ws.send(JSON.stringify({ type: 'hello', instanceId: INSTANCE, secret: PHONE_SECRET, pad: 'x'.repeat(200) }));
    });
    assert.equal(await closed, 1009);
  } finally {
    await relay.close();
  }
});

test('returns 503 when the target instance is not connected', async () => {
  const { relay, port } = await startRelay();
  try {
    const res = await postMcp(port, '{}', {}, 'solis_inst_offline');
    assert.equal(res.status, 503);
  } finally {
    await relay.close();
  }
});

test('configFromEnv requires both secret hashes and parses trusted proxy hops', () => {
  assert.throws(() => configFromEnv({}));
  assert.throws(() => configFromEnv({ RELAY_PHONE_SECRET_HASH: PHONE_SECRET_HASH }));
  assert.throws(() => createRelayServer({
    port: 0,
    phoneSecretHash: PHONE_SECRET_HASH,
    agentSecretHash: PHONE_SECRET_HASH,
  }));
  assert.throws(() => configFromEnv({
    RELAY_PHONE_SECRET_HASH: PHONE_SECRET_HASH,
    RELAY_AGENT_SECRET_HASH: PHONE_SECRET_HASH,
  }));
  assert.throws(() => configFromEnv({
    RELAY_PHONE_SECRET_HASH: PHONE_SECRET_HASH,
    RELAY_AGENT_SECRET_HASH: PHONE_SECRET_HASH.toUpperCase(),
  }));
  assert.throws(() => configFromEnv({
    RELAY_PHONE_SECRET_HASH: PHONE_SECRET_HASH,
    RELAY_AGENT_SECRET_HASH: AGENT_SECRET_HASH,
    RELAY_TRUSTED_PROXY_HOPS: '-1',
  }));
  const parsed = configFromEnv({
    RELAY_PHONE_SECRET_HASH: PHONE_SECRET_HASH,
    RELAY_AGENT_SECRET_HASH: AGENT_SECRET_HASH,
    RELAY_TRUSTED_PROXY_HOPS: '2',
  });
  assert.equal(parsed.trustedProxyHops, 2);
  assert.equal(parsed.phoneSecretHash, PHONE_SECRET_HASH);
  assert.equal(parsed.agentSecretHash, AGENT_SECRET_HASH);
});
