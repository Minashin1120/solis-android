import http from 'node:http';
import crypto from 'node:crypto';
import { isIP } from 'node:net';
import { pathToFileURL } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';

export const DEFAULT_PORT = 18765;
export const MCP_PROTOCOL_VERSION = '2026-07-28';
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
  pingIntervalMs: 30_000,
  headersTimeoutMs: 15_000,
  requestTimeoutMs: 60_000,
  keepAliveTimeoutMs: 5_000,
  maxHttpConnections: 256,
  minSecretLength: 16,
  maxSecretLength: 512,
  maxInstanceIdLength: 128,
});

const FORWARDED_HEADER_NAMES = new Set([
  'content-type',
  'x-solis-instance-id',
  'x-solis-agent-id',
  'x-solis-timestamp',
  'x-solis-nonce',
  'x-solis-signature',
]);

function sha256Hex(value) {
  return crypto.createHash('sha256').update(String(value ?? ''), 'utf8').digest('hex');
}

function isHex64(value) {
  return typeof value === 'string' && /^[0-9a-fA-F]{64}$/.test(value);
}

function readBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let settled = false;
    const fail = (err) => {
      if (settled) return;
      settled = true;
      reject(err);
    };
    req.on('data', (chunk) => {
      if (settled) return;
      total += chunk.length;
      if (total > maxBytes) {
        fail(Object.assign(new Error('Payload Too Large'), { status: 413 }));
        req.removeAllListeners('data');
        req.resume();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (settled) return;
      settled = true;
      resolve(Buffer.concat(chunks, total));
    });
    req.on('error', (err) => fail(err));
    req.on('aborted', () => fail(Object.assign(new Error('Request aborted'), { status: 400 })));
  });
}

function normalizeRetryAfterSec(value, status) {
  return status === 429 && Number.isInteger(value) && value >= 1 && value <= 3600
    ? value
    : null;
}

function respondRaw(res, status, bodyBuffer, { includeMcpHeaders = true, retryAfterSec = null } = {}) {
  if (res.writableEnded) return;
  const headers = {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': bodyBuffer.length,
    'Connection': 'close',
  };
  if (includeMcpHeaders) headers['MCP-Protocol-Version'] = MCP_PROTOCOL_VERSION;
  const retryAfter = normalizeRetryAfterSec(retryAfterSec, status);
  if (retryAfter !== null) headers['Retry-After'] = String(retryAfter);
  try {
    res.writeHead(status, headers);
    res.end(bodyBuffer);
  } catch {
    // Client disappeared while responding; nothing else to do.
  }
}

function respondJson(res, status, obj, options) {
  respondRaw(res, status, Buffer.from(JSON.stringify(obj), 'utf8'), options);
}

export function createRelayServer(config = {}) {
  if (!isHex64(config.phoneSecretHash)) {
    throw new Error('RELAY_PHONE_SECRET_HASH must be a 64-character SHA-256 hex string');
  }
  if (!isHex64(config.agentSecretHash)) {
    throw new Error('RELAY_AGENT_SECRET_HASH must be a 64-character SHA-256 hex string');
  }
  const phoneSecretHashHex = config.phoneSecretHash.toLowerCase();
  const agentSecretHashHex = config.agentSecretHash.toLowerCase();
  if (phoneSecretHashHex === agentSecretHashHex) {
    throw new Error('RELAY_PHONE_SECRET_HASH and RELAY_AGENT_SECRET_HASH must be different');
  }
  const phoneSecretHashBuffer = Buffer.from(phoneSecretHashHex, 'hex');
  const agentSecretHashBuffer = Buffer.from(agentSecretHashHex, 'hex');
  const trustedProxyHops = config.trustedProxyHops ?? 0;
  if (!Number.isInteger(trustedProxyHops) || trustedProxyHops < 0 || trustedProxyHops > 10) {
    throw new Error('RELAY_TRUSTED_PROXY_HOPS must be an integer between 0 and 10');
  }

  const cfg = {
    port: config.port ?? DEFAULT_PORT,
    host: '127.0.0.1',
    phoneSecretHash: phoneSecretHashHex,
    agentSecretHash: agentSecretHashHex,
    trustedProxyHops,
    instanceId: typeof config.instanceId === 'string' && config.instanceId.trim()
      ? config.instanceId.trim()
      : null,
    maxBodyBytes: config.maxBodyBytes ?? DEFAULTS.maxBodyBytes,
    maxFrameBytes: config.maxFrameBytes ?? DEFAULTS.maxFrameBytes,
    preHelloMaxFrameBytes: config.preHelloMaxFrameBytes ?? DEFAULTS.preHelloMaxFrameBytes,
    maxRequestsPerMinPerIp: config.maxRequestsPerMinPerIp ?? DEFAULTS.maxRequestsPerMinPerIp,
    authFailureLimitPerMin: config.authFailureLimitPerMin ?? DEFAULTS.authFailureLimitPerMin,
    maxConcurrentPerInstance: config.maxConcurrentPerInstance ?? DEFAULTS.maxConcurrentPerInstance,
    responseTimeoutMs: config.responseTimeoutMs ?? DEFAULTS.responseTimeoutMs,
    maxConnections: config.maxConnections ?? DEFAULTS.maxConnections,
    maxConnectionsPerIp: config.maxConnectionsPerIp ?? DEFAULTS.maxConnectionsPerIp,
    helloTimeoutMs: config.helloTimeoutMs ?? DEFAULTS.helloTimeoutMs,
    pingIntervalMs: config.pingIntervalMs ?? DEFAULTS.pingIntervalMs,
    headersTimeoutMs: config.headersTimeoutMs ?? DEFAULTS.headersTimeoutMs,
    requestTimeoutMs: config.requestTimeoutMs ?? DEFAULTS.requestTimeoutMs,
    keepAliveTimeoutMs: config.keepAliveTimeoutMs ?? DEFAULTS.keepAliveTimeoutMs,
    maxHttpConnections: config.maxHttpConnections ?? DEFAULTS.maxHttpConnections,
    minSecretLength: config.minSecretLength ?? DEFAULTS.minSecretLength,
    maxSecretLength: config.maxSecretLength ?? DEFAULTS.maxSecretLength,
    maxInstanceIdLength: config.maxInstanceIdLength ?? DEFAULTS.maxInstanceIdLength,
    logger: config.logger ?? ((entry) => console.log(JSON.stringify(entry))),
  };

  function log(event, status = 0, size = 0) {
    try {
      cfg.logger({
        ts: new Date().toISOString(),
        event,
        status,
        size,
      });
    } catch {
      // Logging must never affect request handling.
    }
  }

  function clientIp(req) {
    const socketIp = req.socket.remoteAddress ?? 'unknown';
    if (cfg.trustedProxyHops <= 0) return socketIp;
    const header = req.headers['x-forwarded-for'];
    if (typeof header !== 'string') return socketIp;
    const parts = header.split(',').map((part) => part.trim()).filter((part) => part.length > 0);
    if (parts.length < cfg.trustedProxyHops) return socketIp;
    const candidate = parts[parts.length - cfg.trustedProxyHops].replace(/^\[|\]$/g, '');
    return isIP(candidate) ? candidate : socketIp;
  }

  function secretMatches(candidate, expectedHashBuffer) {
    if (
      typeof candidate !== 'string' ||
      candidate.length < cfg.minSecretLength ||
      candidate.length > cfg.maxSecretLength
    ) {
      return false;
    }
    const provided = Buffer.from(sha256Hex(candidate), 'hex');
    if (provided.length !== expectedHashBuffer.length) return false;
    return crypto.timingSafeEqual(provided, expectedHashBuffer);
  }

  const requestWindows = new Map();
  function allowRequestPerMinute(ip) {
    const now = Date.now();
    let entry = requestWindows.get(ip);
    if (!entry || now - entry.start >= 60_000) {
      entry = { start: now, count: 0 };
      requestWindows.set(ip, entry);
    }
    entry.count += 1;
    if (requestWindows.size > 2048) {
      for (const [key, value] of requestWindows) {
        if (now - value.start >= 60_000) requestWindows.delete(key);
      }
    }
    return entry.count <= cfg.maxRequestsPerMinPerIp;
  }

  const authFailures = new Map();
  function authFailureWindow(ip) {
    const now = Date.now();
    let entry = authFailures.get(ip);
    if (!entry || now - entry.start >= 60_000) {
      entry = { start: now, count: 0 };
      authFailures.set(ip, entry);
    }
    return entry;
  }
  function isAuthRateLimited(ip) {
    const now = Date.now();
    const entry = authFailures.get(ip);
    if (!entry) return false;
    if (now - entry.start >= 60_000) {
      authFailures.delete(ip);
      return false;
    }
    return entry.count >= cfg.authFailureLimitPerMin;
  }
  function recordAuthFailure(ip) {
    const entry = authFailureWindow(ip);
    entry.count = Math.min(entry.count + 1, cfg.authFailureLimitPerMin + 1);
    if (authFailures.size > 2048) {
      for (const [key, value] of authFailures) {
        if (Date.now() - value.start >= 60_000) authFailures.delete(key);
      }
    }
  }
  function resetAuthFailures(ip) {
    authFailures.delete(ip);
  }

  const connectionsByIp = new Map();
  const instanceConnections = new Map();
  const pendingById = new Map();
  const inFlightByInstance = new Map();

  const server = http.createServer(async (req, res) => {
    const pathname = (() => {
      try {
        return new URL(req.url ?? '/', 'http://127.0.0.1').pathname;
      } catch {
        return '/';
      }
    })();
    const method = (req.method ?? 'GET').toUpperCase();

    if (pathname === '/health') {
      if (method !== 'GET') {
        respondJson(res, 405, { error: 'Method Not Allowed' }, { includeMcpHeaders: false });
        return;
      }
      respondRaw(res, 200, Buffer.from('{"status":"ok"}', 'utf8'), { includeMcpHeaders: false });
      return;
    }

    if (pathname !== '/mcp') {
      respondJson(res, 404, { error: 'Not Found' });
      return;
    }
    if (method !== 'POST') {
      respondJson(res, 405, { error: 'Method Not Allowed. Use POST /mcp' });
      return;
    }
    if (req.headers['origin'] !== undefined) {
      respondJson(res, 403, { error: 'Forbidden Origin header' });
      log('mcp_origin_denied', 403, 0);
      return;
    }

    const ip = clientIp(req);
    const providedSecret = req.headers['x-solis-relay-secret'];
    if (typeof providedSecret !== 'string' || !secretMatches(providedSecret, agentSecretHashBuffer)) {
      const limited = isAuthRateLimited(ip);
      recordAuthFailure(ip);
      if (limited) {
        respondJson(res, 429, { error: 'Too many failed authentication attempts' });
        log('mcp_auth_rate_limited', 429, 0);
      } else {
        respondJson(res, 401, { error: 'Unauthorized' });
        log('mcp_auth_failed', 401, 0);
      }
      return;
    }
    resetAuthFailures(ip);
    if (!allowRequestPerMinute(ip)) {
      respondJson(res, 429, { error: 'Rate limit exceeded' });
      log('mcp_rate_limited', 429, 0);
      return;
    }

    const rawInstance = req.headers['x-solis-instance-id'];
    const instanceId = typeof rawInstance === 'string' ? rawInstance.trim() : '';
    if (!instanceId || instanceId.length > cfg.maxInstanceIdLength || /[\u0000-\u001f\u007f]/.test(instanceId)) {
      respondJson(res, 400, { error: 'Missing or invalid X-Solis-Instance-Id' });
      return;
    }
    if (cfg.instanceId && instanceId !== cfg.instanceId) {
      respondJson(res, 403, { error: 'Instance not allowed' });
      log('mcp_instance_denied', 403, 0);
      return;
    }

    const ws = instanceConnections.get(instanceId);
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      respondJson(res, 503, { error: 'Phone not connected' });
      log('mcp_unavailable', 503, 0);
      return;
    }

    const contentLength = req.headers['content-length'];
    if (contentLength !== undefined) {
      const parsed = Number(contentLength);
      if (!Number.isFinite(parsed) || parsed < 0) {
        respondJson(res, 400, { error: 'Invalid Content-Length' });
        return;
      }
      if (parsed > cfg.maxBodyBytes) {
        respondJson(res, 413, { error: 'Payload Too Large' });
        log('mcp_body_too_large', 413, 0);
        req.resume();
        return;
      }
    }

    const reserved = inFlightByInstance.get(instanceId) ?? 0;
    if (reserved >= cfg.maxConcurrentPerInstance) {
      respondJson(res, 429, { error: 'Too many concurrent requests for this instance' });
      log('mcp_concurrency_limited', 429, 0);
      return;
    }
    inFlightByInstance.set(instanceId, reserved + 1);
    let slotReleased = false;
    function releaseSlot() {
      if (slotReleased) return;
      slotReleased = true;
      const current = inFlightByInstance.get(instanceId) ?? 1;
      if (current <= 1) inFlightByInstance.delete(instanceId);
      else inFlightByInstance.set(instanceId, current - 1);
    }

    let body;
    try {
      body = await readBody(req, cfg.maxBodyBytes);
    } catch (err) {
      releaseSlot();
      if (res.writableEnded) return;
      const status = err?.status ?? 400;
      respondJson(res, status, { error: status === 413 ? 'Payload Too Large' : 'Bad Request' });
      log(status === 413 ? 'mcp_body_too_large' : 'mcp_bad_request', status, 0);
      return;
    }
    if (ws.readyState !== WebSocket.OPEN) {
      releaseSlot();
      respondJson(res, 503, { error: 'Phone not connected' });
      log('mcp_unavailable', 503, 0);
      return;
    }

    const forwardHeaders = {};
    for (const [name, value] of Object.entries(req.headers)) {
      const lower = name.toLowerCase();
      if (!FORWARDED_HEADER_NAMES.has(lower)) continue;
      forwardHeaders[lower] = Array.isArray(value) ? value.join(', ') : String(value);
    }

    const id = crypto.randomUUID();
    let settled = false;
    const clearPending = () => {
      if (timer) clearTimeout(timer);
      pendingById.delete(id);
      releaseSlot();
    };

    const pending = {
      id,
      ws,
      instanceId,
      complete(status, bodyBuffer, retryAfterSec = null) {
        if (settled) return;
        settled = true;
        clearPending();
        respondRaw(res, status, bodyBuffer, { retryAfterSec });
        log('mcp_response', status, bodyBuffer.length);
      },
      fail(status, message) {
        if (settled) return;
        settled = true;
        clearPending();
        respondJson(res, status, { error: message });
        log('mcp_response_error', status, 0);
      },
    };

    let timer = null;
    timer = setTimeout(() => {
      const current = pendingById.get(id);
      if (!current) return;
      current.fail(504, 'Gateway Timeout');
    }, cfg.responseTimeoutMs);

    pendingById.set(id, pending);

    const frame = JSON.stringify({
      type: 'request',
      id,
      headers: forwardHeaders,
      bodyBase64: body.toString('base64'),
    });
    if (Buffer.byteLength(frame, 'utf8') > cfg.maxFrameBytes) {
      pending.fail(413, 'Payload Too Large');
      return;
    }

    try {
      ws.send(frame, (err) => {
        if (err) pending.fail(503, 'Phone connection failed');
      });
    } catch {
      pending.fail(503, 'Phone connection failed');
      return;
    }
    log('mcp_forwarded', 0, body.length);
  });

  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: cfg.maxFrameBytes,
    perMessageDeflate: false,
  });

  function rejectSocket(ws, code, reason) {
    try {
      ws.close(code, reason);
      const timer = setTimeout(() => {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
      }, 1000);
      timer.unref?.();
    } catch {
      try {
        ws.terminate();
      } catch {
        // ignore
      }
    }
  }

  server.on('upgrade', (req, socket, head) => {
    const pathname = (() => {
      try {
        return new URL(req.url ?? '/', 'http://127.0.0.1').pathname;
      } catch {
        return '/';
      }
    })();
    if (pathname !== '/relay') {
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      wss.emit('connection', ws, req);
    });
  });

  function rejectPendingForSocket(ws, status, message) {
    for (const pending of [...pendingById.values()]) {
      if (pending.ws === ws) pending.fail(status, message);
    }
  }

  wss.on('connection', (ws, req) => {
    ws.on('error', () => {
      // Ignore socket errors; close handler performs cleanup.
    });
    const ip = clientIp(req);
    if (
      wss.clients.size > cfg.maxConnections ||
      (connectionsByIp.get(ip) ?? 0) >= cfg.maxConnectionsPerIp
    ) {
      rejectSocket(ws, 1013, 'Too many connections');
      log('ws_connection_limited', 429, 0);
      return;
    }
    connectionsByIp.set(ip, (connectionsByIp.get(ip) ?? 0) + 1);

    const state = {
      ip,
      helloDone: false,
      instanceId: null,
      alive: true,
    };
    ws.relayState = state;

    const helloTimer = setTimeout(() => {
      if (!state.helloDone) {
        try {
          ws.close(4008, 'Hello timeout');
        } catch {
          try {
            ws.terminate();
          } catch {
            // ignore
          }
        }
        const killTimer = setTimeout(() => {
          try {
            ws.terminate();
          } catch {
            // ignore
          }
        }, 1000);
        killTimer.unref?.();
        log('ws_hello_timeout', 408, 0);
      }
    }, cfg.helloTimeoutMs);
    helloTimer.unref?.();

    const closeSocket = (code, reason) => {
      clearTimeout(helloTimer);
      rejectSocket(ws, code, reason);
    };

    ws.on('pong', () => {
      state.alive = true;
    });
    ws.on('close', () => {
      clearTimeout(helloTimer);
      const remaining = (connectionsByIp.get(ip) ?? 1) - 1;
      if (remaining <= 0) connectionsByIp.delete(ip);
      else connectionsByIp.set(ip, remaining);
      if (state.instanceId && instanceConnections.get(state.instanceId) === ws) {
        instanceConnections.delete(state.instanceId);
      }
      rejectPendingForSocket(ws, 503, 'Phone disconnected');
      log('ws_closed', 0, 0);
    });

    ws.on('message', (data, isBinary) => {
      state.alive = true;
      if (isBinary) {
        closeSocket(4400, 'Text frames only');
        return;
      }
      const text = typeof data === 'string' ? data : data.toString('utf8');
      const frameSize = Buffer.byteLength(text, 'utf8');
      if (frameSize > cfg.maxFrameBytes) {
        closeSocket(1009, 'Frame too large');
        log('ws_frame_too_large', 413, frameSize);
        return;
      }
      if (!state.helloDone && frameSize > cfg.preHelloMaxFrameBytes) {
        closeSocket(1009, 'Frame too large');
        log('ws_pre_hello_frame_too_large', 413, frameSize);
        return;
      }

      let msg;
      try {
        msg = JSON.parse(text);
      } catch {
        closeSocket(4400, 'Malformed JSON');
        return;
      }

      if (!state.helloDone) {
        if (!msg || typeof msg !== 'object' || Array.isArray(msg) || msg.type !== 'hello') {
          closeSocket(4400, 'Expected hello first');
          return;
        }
        const instanceId = typeof msg.instanceId === 'string' ? msg.instanceId.trim() : '';
        const secret = typeof msg.secret === 'string' ? msg.secret : '';
        if (
          !instanceId ||
          instanceId.length > cfg.maxInstanceIdLength ||
          /[\u0000-\u001f\u007f]/.test(instanceId) ||
          !secret ||
          !secretMatches(secret, phoneSecretHashBuffer)
        ) {
          const limited = isAuthRateLimited(ip);
          recordAuthFailure(ip);
          if (limited) {
            closeSocket(4029, 'Rate limited');
            log('ws_hello_rate_limited', 429, frameSize);
          } else {
            closeSocket(4001, 'Unauthorized');
            log('ws_hello_auth_failed', 401, frameSize);
          }
          return;
        }
        if (cfg.instanceId && instanceId !== cfg.instanceId) {
          closeSocket(4003, 'Instance not allowed');
          log('ws_instance_denied', 403, frameSize);
          return;
        }

        resetAuthFailures(ip);
        clearTimeout(helloTimer);
        state.helloDone = true;
        state.instanceId = instanceId;

        const previous = instanceConnections.get(instanceId);
        if (previous && previous !== ws) {
          rejectPendingForSocket(previous, 503, 'Phone reconnected');
          try {
            previous.close(4000, 'Replaced');
          } catch {
            previous.terminate();
          }
        }
        instanceConnections.set(instanceId, ws);
        try {
          ws.send(JSON.stringify({ type: 'hello_ok' }));
        } catch {
          closeSocket(1011, 'Hello ack failed');
          return;
        }
        log('ws_hello_ok', 200, frameSize);
        return;
      }

      if (!msg || typeof msg !== 'object' || Array.isArray(msg)) return;
      if (msg.type === 'response') {
        const id = typeof msg.id === 'string' ? msg.id : '';
        const pending = pendingById.get(id);
        if (!pending || pending.ws !== ws) return;
        const status = Number.isInteger(msg.status) && msg.status >= 100 && msg.status <= 599
          ? msg.status
          : 502;
        let bodyBuffer;
        try {
          const b64 = typeof msg.bodyBase64 === 'string' ? msg.bodyBase64 : '';
          bodyBuffer = Buffer.from(b64, 'base64');
        } catch {
          pending.fail(502, 'Invalid response body');
          return;
        }
        pending.complete(status, bodyBuffer, normalizeRetryAfterSec(msg.retryAfterSec, status));
        return;
      }
      if (msg.type === 'event') {
        const eventName = typeof msg.event === 'string' ? msg.event : '';
        log(eventName === 'notification' ? 'ws_event_notification' : 'ws_event_other', 200, frameSize);
      }
    });
  });

  const pingTimer = setInterval(() => {
    for (const ws of wss.clients) {
      const state = ws.relayState;
      if (!state) continue;
      if (!state.alive) {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
        continue;
      }
      state.alive = false;
      try {
        ws.ping();
      } catch {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
      }
    }
  }, cfg.pingIntervalMs);
  pingTimer.unref?.();

  server.headersTimeout = cfg.headersTimeoutMs;
  server.requestTimeout = cfg.requestTimeoutMs;
  server.keepAliveTimeout = cfg.keepAliveTimeoutMs;
  server.maxHeadersCount = 64;
  server.maxConnections = cfg.maxHttpConnections;

  let actualPort = null;

  function listen() {
    return new Promise((resolve, reject) => {
      const onError = (err) => {
        server.removeListener('listening', onListening);
        reject(err);
      };
      const onListening = () => {
        server.removeListener('error', onError);
        const address = server.address();
        actualPort = typeof address === 'object' && address ? address.port : cfg.port;
        resolve(actualPort);
      };
      server.once('error', onError);
      server.once('listening', onListening);
      server.listen(cfg.port, cfg.host);
    });
  }

  function close() {
    clearInterval(pingTimer);
    for (const pending of [...pendingById.values()]) {
      pending.fail(503, 'Relay shutting down');
    }
    for (const ws of wss.clients) {
      try {
        ws.terminate();
      } catch {
        // ignore
      }
    }
    return new Promise((resolve) => {
      wss.close(() => {
        if (!server.listening) {
          resolve();
          return;
        }
        server.close(() => resolve());
      });
      if (server.listening) server.closeIdleConnections?.();
    });
  }

  return {
    server,
    wss,
    listen,
    close,
    get port() {
      return actualPort ?? cfg.port;
    },
    config: cfg,
  };
}

export function configFromEnv(env) {
  if (!isHex64(env.RELAY_PHONE_SECRET_HASH)) {
    throw new Error('RELAY_PHONE_SECRET_HASH is required and must be a 64-character SHA-256 hex string');
  }
  if (!isHex64(env.RELAY_AGENT_SECRET_HASH)) {
    throw new Error('RELAY_AGENT_SECRET_HASH is required and must be a 64-character SHA-256 hex string');
  }
  if (env.RELAY_PHONE_SECRET_HASH.toLowerCase() === env.RELAY_AGENT_SECRET_HASH.toLowerCase()) {
    throw new Error('RELAY_PHONE_SECRET_HASH and RELAY_AGENT_SECRET_HASH must be different');
  }
  const rawPort = env.PORT;
  const port = rawPort === undefined || rawPort === '' ? DEFAULT_PORT : Number(rawPort);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error('PORT must be an integer between 0 and 65535');
  }
  const rawHops = env.RELAY_TRUSTED_PROXY_HOPS;
  const trustedProxyHops = rawHops === undefined || rawHops === '' ? 0 : Number(rawHops);
  if (!Number.isInteger(trustedProxyHops) || trustedProxyHops < 0 || trustedProxyHops > 10) {
    throw new Error('RELAY_TRUSTED_PROXY_HOPS must be an integer between 0 and 10');
  }
  return {
    port,
    phoneSecretHash: env.RELAY_PHONE_SECRET_HASH.toLowerCase(),
    agentSecretHash: env.RELAY_AGENT_SECRET_HASH.toLowerCase(),
    trustedProxyHops,
    instanceId: env.RELAY_INSTANCE_ID || null,
  };
}

async function main() {
  let relay;
  try {
    relay = createRelayServer(configFromEnv(process.env));
    const port = await relay.listen();
    console.log(JSON.stringify({
      ts: new Date().toISOString(),
      event: 'relay_listening',
      status: 0,
      size: port,
    }));
  } catch (err) {
    console.error(JSON.stringify({
      ts: new Date().toISOString(),
      event: 'relay_start_failed',
      status: 0,
      size: 0,
    }));
    process.exit(1);
  }
  const shutdown = async () => {
    try {
      await relay.close();
    } finally {
      process.exit(0);
    }
  };
  process.on('SIGTERM', shutdown);
  process.on('SIGINT', shutdown);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
