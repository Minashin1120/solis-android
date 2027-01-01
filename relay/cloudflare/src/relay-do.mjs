import { DurableObject } from 'cloudflare:workers';
import {
  DEFAULTS,
  MCP_PROTOCOL_VERSION,
  RATE_WINDOW_MS,
  base64ToBytes,
  buildRequestFrame,
  clientIpFromHeaders,
  consumeRequestWindow,
  filterForwardedHeaders,
  isAuthFailureLimited,
  isValidInstanceId,
  matchesSecretHash,
  normalizeResponseStatus,
  normalizeRetryAfterSec,
  parseRelayConfig,
  recordAuthFailureWindow,
  utf8ByteLength,
} from './pure.mjs';

const WS_OPEN = 1;

function logEvent(event, status = 0, size = 0) {
  try {
    console.log(JSON.stringify({
      ts: new Date().toISOString(),
      event,
      status,
      size,
    }));
  } catch {
    // Logging must never affect request handling.
  }
}

function jsonResponse(status, body, { includeMcpHeaders = true } = {}) {
  const bytes = new TextEncoder().encode(JSON.stringify(body));
  const headers = { 'Content-Type': 'application/json; charset=utf-8' };
  if (includeMcpHeaders) headers['MCP-Protocol-Version'] = MCP_PROTOCOL_VERSION;
  return new Response(bytes, { status, headers });
}

function rawMcpResponse(status, bodyBytes, retryAfterSec = null) {
  let finalStatus = Number.isInteger(status) ? status : 502;
  if (finalStatus < 200 || finalStatus > 599) finalStatus = 502;
  const headers = {
    'Content-Type': 'application/json; charset=utf-8',
    'MCP-Protocol-Version': MCP_PROTOCOL_VERSION,
  };
  const retryAfter = normalizeRetryAfterSec(retryAfterSec, finalStatus);
  if (retryAfter !== null) headers['Retry-After'] = String(retryAfter);
  const nullBody = finalStatus === 204 || finalStatus === 205 || finalStatus === 304;
  return new Response(nullBody ? null : bodyBytes, { status: finalStatus, headers });
}

async function readBodyLimited(request, maxBytes) {
  if (!request.body) return new Uint8Array(0);
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        try {
          await reader.cancel();
        } catch {
          // Ignore cancel errors.
        }
        throw Object.assign(new Error('Payload Too Large'), { status: 413 });
      }
      chunks.push(value);
    }
  } catch (err) {
    if (err?.status === 413) throw err;
    throw Object.assign(new Error('Bad Request'), { status: 400 });
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

export class SolisRelayDO extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.config = parseRelayConfig(env);
    this.pendingById = new Map();
    this.inFlightByInstance = new Map();
    this.ctx.storage.sql.exec(`
      CREATE TABLE IF NOT EXISTS rate_limits (
        kind TEXT NOT NULL,
        ip TEXT NOT NULL,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL,
        PRIMARY KEY (kind, ip)
      )
    `);
  }

  // ---- Persistent rate limits (survive hibernation via SQLite storage) ----

  getRateEntry(kind, ip) {
    const rows = this.ctx.storage.sql.exec(
      'SELECT window_start, count FROM rate_limits WHERE kind = ? AND ip = ?',
      kind,
      ip,
    ).toArray();
    if (!rows.length) return null;
    return { start: rows[0].window_start, count: rows[0].count };
  }

  putRateEntry(kind, ip, entry, now) {
    this.ctx.storage.sql.exec(
      `INSERT INTO rate_limits (kind, ip, window_start, count)
       VALUES (?, ?, ?, ?)
       ON CONFLICT(kind, ip) DO UPDATE SET
         window_start = excluded.window_start,
         count = excluded.count`,
      kind,
      ip,
      entry.start,
      entry.count,
    );
    this.ctx.storage.sql.exec(
      'DELETE FROM rate_limits WHERE window_start <= ?',
      now - RATE_WINDOW_MS,
    );
  }

  deleteRateEntry(kind, ip) {
    this.ctx.storage.sql.exec(
      'DELETE FROM rate_limits WHERE kind = ? AND ip = ?',
      kind,
      ip,
    );
  }

  isAuthRateLimited(ip) {
    const now = Date.now();
    const entry = this.getRateEntry('auth', ip);
    if (!entry) return false;
    if (now - entry.start >= RATE_WINDOW_MS || now < entry.start) {
      this.deleteRateEntry('auth', ip);
      return false;
    }
    return isAuthFailureLimited(entry, now, DEFAULTS.authFailureLimitPerMin);
  }

  recordAuthFailure(ip) {
    const now = Date.now();
    const entry = recordAuthFailureWindow(
      this.getRateEntry('auth', ip),
      now,
      DEFAULTS.authFailureLimitPerMin,
    );
    this.putRateEntry('auth', ip, entry, now);
  }

  resetAuthFailures(ip) {
    this.deleteRateEntry('auth', ip);
  }

  allowRequestPerMinute(ip) {
    const now = Date.now();
    const result = consumeRequestWindow(
      this.getRateEntry('req', ip),
      now,
      DEFAULTS.maxRequestsPerMinPerIp,
    );
    this.putRateEntry('req', ip, result.entry, now);
    return result.allowed;
  }

  // ---- WebSocket attachments / connection helpers ----

  socketAttachment(ws) {
    const att = ws.deserializeAttachment();
    if (att && typeof att === 'object' && att.v === 1) return att;
    return {
      v: 1,
      ip: 'unknown',
      helloDone: true,
      instanceId: null,
      helloDeadline: 0,
      rejected: true,
      timedOut: false,
    };
  }

  findAuthenticatedSocket(instanceId) {
    let match = null;
    for (const ws of this.ctx.getWebSockets()) {
      if (ws.readyState !== WS_OPEN) continue;
      const att = this.socketAttachment(ws);
      if (!att.rejected && !att.timedOut && att.helloDone && att.instanceId === instanceId) {
        match = ws;
      }
    }
    return match;
  }

  rejectPendingForSocket(ws, status, message) {
    for (const pending of [...this.pendingById.values()]) {
      if (pending.ws === ws) pending.fail(status, message);
    }
  }

  closeSocket(ws, code, reason) {
    try {
      ws.close(code, reason);
    } catch {
      try {
        ws.close();
      } catch {
        // Ignore close errors.
      }
    }
  }

  closeSocketFinal(ws, att, code, reason) {
    if (att && typeof att === 'object') {
      att.rejected = true;
      try {
        ws.serializeAttachment(att);
      } catch {
        // Attachment may be unavailable while closing.
      }
    }
    this.closeSocket(ws, code, reason);
  }

  reserveSlot(instanceId) {
    const current = this.inFlightByInstance.get(instanceId) ?? 0;
    if (current >= DEFAULTS.maxConcurrentPerInstance) return null;
    this.inFlightByInstance.set(instanceId, current + 1);
    let released = false;
    return () => {
      if (released) return;
      released = true;
      const count = this.inFlightByInstance.get(instanceId) ?? 1;
      if (count <= 1) this.inFlightByInstance.delete(instanceId);
      else this.inFlightByInstance.set(instanceId, count - 1);
    };
  }

  // ---- Hello timeout enforcement with Durable Object alarms ----

  async scheduleHelloAlarm() {
    let earliest = null;
    for (const ws of this.ctx.getWebSockets()) {
      const att = this.socketAttachment(ws);
      if (!att.helloDone && !att.rejected && !att.timedOut) {
        if (typeof att.helloDeadline === 'number' && Number.isFinite(att.helloDeadline)) {
          if (earliest === null || att.helloDeadline < earliest) earliest = att.helloDeadline;
        }
      }
    }
    const current = await this.ctx.storage.getAlarm();
    if (earliest === null) {
      if (current !== null) await this.ctx.storage.deleteAlarm();
      return;
    }
    const target = Math.max(earliest, Date.now() + 1);
    if (current === null || current > target) {
      await this.ctx.storage.setAlarm(target);
    }
  }

  async alarm() {
    const now = Date.now();
    let next = null;
    for (const ws of this.ctx.getWebSockets()) {
      const att = this.socketAttachment(ws);
      if (att.helloDone || att.rejected || att.timedOut) continue;
      if (typeof att.helloDeadline !== 'number' || att.helloDeadline <= now) {
        att.timedOut = true;
        ws.serializeAttachment(att);
        this.closeSocket(ws, 4008, 'Hello timeout');
        logEvent('ws_hello_timeout', 408, 0);
      } else if (next === null || att.helloDeadline < next) {
        next = att.helloDeadline;
      }
    }
    if (next !== null) {
      await this.ctx.storage.setAlarm(next);
    }
  }

  // ---- HTTP entry inside the Durable Object ----

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === '/relay') {
      const method = (request.method ?? 'GET').toUpperCase();
      const upgrade = request.headers.get('upgrade');
      if (method !== 'GET' || !upgrade || upgrade.toLowerCase() !== 'websocket') {
        return jsonResponse(404, { error: 'Not Found' });
      }
      return this.handleWebSocketUpgrade(request);
    }
    if (url.pathname !== '/mcp') {
      return jsonResponse(404, { error: 'Not Found' });
    }
    return this.handleMcp(request);
  }

  async handleWebSocketUpgrade(request) {
    if (!this.config.ok) {
      logEvent('relay_not_configured', 503, 0);
      return jsonResponse(503, { error: 'Relay not configured' }, { includeMcpHeaders: false });
    }
    const ip = clientIpFromHeaders(request.headers);
    const sockets = this.ctx.getWebSockets();
    let sameIp = 0;
    for (const socket of sockets) {
      const att = this.socketAttachment(socket);
      if (!att.rejected && att.ip === ip) sameIp += 1;
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    if (
      sockets.length >= DEFAULTS.maxConnections ||
      sameIp >= DEFAULTS.maxConnectionsPerIp
    ) {
      this.ctx.acceptWebSocket(server);
      server.serializeAttachment({
        v: 1,
        ip,
        helloDone: true,
        instanceId: null,
        helloDeadline: 0,
        rejected: true,
        timedOut: false,
      });
      this.closeSocket(server, 1013, 'Too many connections');
      logEvent('ws_connection_limited', 429, 0);
      return new Response(null, { status: 101, webSocket: client });
    }

    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({
      v: 1,
      ip,
      helloDone: false,
      instanceId: null,
      helloDeadline: Date.now() + DEFAULTS.helloTimeoutMs,
      rejected: false,
      timedOut: false,
    });
    await this.scheduleHelloAlarm();
    return new Response(null, { status: 101, webSocket: client });
  }

  async handleMcp(request) {
    if (!this.config.ok) {
      logEvent('relay_not_configured', 503, 0);
      return jsonResponse(503, { error: 'Relay not configured' });
    }
    const method = (request.method ?? 'GET').toUpperCase();
    if (method !== 'POST') {
      return jsonResponse(405, { error: 'Method Not Allowed. Use POST /mcp' });
    }
    if (request.headers.has('origin')) {
      logEvent('mcp_origin_denied', 403, 0);
      return jsonResponse(403, { error: 'Forbidden Origin header' });
    }

    const ip = clientIpFromHeaders(request.headers);
    const providedSecret = request.headers.get('x-solis-relay-secret');
    if (!matchesSecretHash(providedSecret, this.config.agentSecretHash)) {
      const limited = this.isAuthRateLimited(ip);
      this.recordAuthFailure(ip);
      if (limited) {
        logEvent('mcp_auth_rate_limited', 429, 0);
        return jsonResponse(429, { error: 'Too many failed authentication attempts' });
      }
      logEvent('mcp_auth_failed', 401, 0);
      return jsonResponse(401, { error: 'Unauthorized' });
    }
    this.resetAuthFailures(ip);
    if (!this.allowRequestPerMinute(ip)) {
      logEvent('mcp_rate_limited', 429, 0);
      return jsonResponse(429, { error: 'Rate limit exceeded' });
    }

    const rawInstance = request.headers.get('x-solis-instance-id');
    const instanceId = typeof rawInstance === 'string' ? rawInstance.trim() : '';
    if (!isValidInstanceId(instanceId)) {
      return jsonResponse(400, { error: 'Missing or invalid X-Solis-Instance-Id' });
    }
    if (this.config.instanceId && instanceId !== this.config.instanceId) {
      logEvent('mcp_instance_denied', 403, 0);
      return jsonResponse(403, { error: 'Instance not allowed' });
    }

    const ws = this.findAuthenticatedSocket(instanceId);
    if (!ws || ws.readyState !== WS_OPEN) {
      logEvent('mcp_unavailable', 503, 0);
      return jsonResponse(503, { error: 'Phone not connected' });
    }

    const contentLength = request.headers.get('content-length');
    if (contentLength !== null) {
      const parsed = Number(contentLength);
      if (!Number.isFinite(parsed) || parsed < 0) {
        return jsonResponse(400, { error: 'Invalid Content-Length' });
      }
      if (parsed > DEFAULTS.maxBodyBytes) {
        logEvent('mcp_body_too_large', 413, 0);
        return jsonResponse(413, { error: 'Payload Too Large' });
      }
    }

    const releaseSlot = this.reserveSlot(instanceId);
    if (!releaseSlot) {
      logEvent('mcp_concurrency_limited', 429, 0);
      return jsonResponse(429, { error: 'Too many concurrent requests for this instance' });
    }

    let body;
    try {
      body = await readBodyLimited(request, DEFAULTS.maxBodyBytes);
    } catch (err) {
      releaseSlot();
      const status = err?.status === 413 ? 413 : 400;
      logEvent(status === 413 ? 'mcp_body_too_large' : 'mcp_bad_request', status, 0);
      return jsonResponse(status, {
        error: status === 413 ? 'Payload Too Large' : 'Bad Request',
      });
    }

    if (ws.readyState !== WS_OPEN) {
      releaseSlot();
      logEvent('mcp_unavailable', 503, 0);
      return jsonResponse(503, { error: 'Phone not connected' });
    }

    const forwardHeaders = filterForwardedHeaders(request.headers);
    const id = crypto.randomUUID();
    const frameText = buildRequestFrame(id, forwardHeaders, body);
    if (utf8ByteLength(frameText) > DEFAULTS.maxFrameBytes) {
      releaseSlot();
      logEvent('mcp_response_error', 413, 0);
      return jsonResponse(413, { error: 'Payload Too Large' });
    }

    const result = await new Promise((resolve) => {
      let timer = null;
      let settled = false;
      const cleanup = () => {
        if (timer !== null) clearTimeout(timer);
        this.pendingById.delete(id);
        releaseSlot();
      };
      const pending = {
        id,
        ws,
        instanceId,
        complete(status, bodyBytes, retryAfterSec = null) {
          if (settled) return;
          settled = true;
          cleanup();
          logEvent('mcp_response', status, bodyBytes.byteLength);
          resolve({ status, bodyBytes, retryAfterSec });
        },
        fail(status, message) {
          if (settled) return;
          settled = true;
          cleanup();
          logEvent('mcp_response_error', status, 0);
          resolve({ status, error: message });
        },
      };
      timer = setTimeout(() => {
        const current = this.pendingById.get(id);
        if (current) current.fail(504, 'Gateway Timeout');
      }, DEFAULTS.responseTimeoutMs);
      this.pendingById.set(id, pending);

      try {
        ws.send(frameText);
      } catch {
        pending.fail(503, 'Phone connection failed');
        return;
      }
      logEvent('mcp_forwarded', 0, body.byteLength);
    });

    if (result.error) {
      return jsonResponse(result.status, { error: result.error });
    }
    return rawMcpResponse(result.status, result.bodyBytes, result.retryAfterSec);
  }

  // ---- Hibernation WebSocket API handlers ----

  async webSocketMessage(ws, message) {
    const att = this.socketAttachment(ws);
    if (att.rejected || att.timedOut) return;
    if (typeof message !== 'string') {
      this.closeSocketFinal(ws, att, 4400, 'Text frames only');
      return;
    }
    const frameSize = utf8ByteLength(message);
    if (frameSize > DEFAULTS.maxFrameBytes) {
      this.closeSocketFinal(ws, att, 1009, 'Frame too large');
      logEvent('ws_frame_too_large', 413, frameSize);
      return;
    }
    if (!att.helloDone && frameSize > DEFAULTS.preHelloMaxFrameBytes) {
      this.closeSocketFinal(ws, att, 1009, 'Frame too large');
      logEvent('ws_pre_hello_frame_too_large', 413, frameSize);
      return;
    }
    if (
      !att.helloDone &&
      typeof att.helloDeadline === 'number' &&
      Date.now() > att.helloDeadline
    ) {
      att.timedOut = true;
      ws.serializeAttachment(att);
      this.closeSocket(ws, 4008, 'Hello timeout');
      logEvent('ws_hello_timeout', 408, 0);
      return;
    }

    let msg;
    try {
      msg = JSON.parse(message);
    } catch {
      this.closeSocketFinal(ws, att, 4400, 'Malformed JSON');
      return;
    }

    if (!att.helloDone) {
      await this.handleHello(ws, att, msg, frameSize);
      return;
    }
    this.handlePostHello(ws, msg, frameSize);
  }

  async handleHello(ws, att, msg, frameSize) {
    if (!msg || typeof msg !== 'object' || Array.isArray(msg) || msg.type !== 'hello') {
      this.closeSocketFinal(ws, att, 4400, 'Expected hello first');
      return;
    }
    const instanceId = typeof msg.instanceId === 'string' ? msg.instanceId.trim() : '';
    const secret = typeof msg.secret === 'string' ? msg.secret : '';
    const validInstance = isValidInstanceId(instanceId);
    const secretOk = secret.length > 0 &&
      matchesSecretHash(secret, this.config.phoneSecretHash);

    if (!validInstance || !secretOk) {
      const limited = this.isAuthRateLimited(att.ip);
      this.recordAuthFailure(att.ip);
      if (limited) {
        this.closeSocketFinal(ws, att, 4029, 'Rate limited');
        logEvent('ws_hello_rate_limited', 429, frameSize);
      } else {
        this.closeSocketFinal(ws, att, 4001, 'Unauthorized');
        logEvent('ws_hello_auth_failed', 401, frameSize);
      }
      return;
    }
    if (this.config.instanceId && instanceId !== this.config.instanceId) {
      this.closeSocketFinal(ws, att, 4003, 'Instance not allowed');
      logEvent('ws_instance_denied', 403, frameSize);
      return;
    }

    this.resetAuthFailures(att.ip);
    att.helloDone = true;
    att.instanceId = instanceId;
    att.helloDeadline = 0;
    att.timedOut = false;
    ws.serializeAttachment(att);

    for (const other of this.ctx.getWebSockets()) {
      if (other === ws) continue;
      const otherAtt = this.socketAttachment(other);
      if (!otherAtt.rejected && otherAtt.helloDone && otherAtt.instanceId === instanceId) {
        this.rejectPendingForSocket(other, 503, 'Phone reconnected');
        this.closeSocketFinal(other, otherAtt, 4000, 'Replaced');
      }
    }

    try {
      ws.send(JSON.stringify({ type: 'hello_ok' }));
    } catch {
      this.closeSocketFinal(ws, att, 1011, 'Hello ack failed');
      return;
    }
    logEvent('ws_hello_ok', 200, frameSize);
    await this.scheduleHelloAlarm();
  }

  handlePostHello(ws, msg, frameSize) {
    if (!msg || typeof msg !== 'object' || Array.isArray(msg)) return;
    if (msg.type === 'response') {
      const id = typeof msg.id === 'string' ? msg.id : '';
      const pending = this.pendingById.get(id);
      if (!pending || pending.ws !== ws) return;
      const status = normalizeResponseStatus(msg.status);
      let bodyBytes;
      try {
        bodyBytes = base64ToBytes(typeof msg.bodyBase64 === 'string' ? msg.bodyBase64 : '');
      } catch {
        pending.fail(502, 'Invalid response body');
        return;
      }
      pending.complete(status, bodyBytes, normalizeRetryAfterSec(msg.retryAfterSec, status));
      return;
    }
    if (msg.type === 'event') {
      const eventName = typeof msg.event === 'string' ? msg.event : '';
      logEvent(
        eventName === 'notification' ? 'ws_event_notification' : 'ws_event_other',
        200,
        frameSize,
      );
    }
  }

  async webSocketError(ws) {
    const att = this.socketAttachment(ws);
    this.rejectPendingForSocket(ws, 503, 'Phone disconnected');
    this.closeSocketFinal(ws, att, 1011, 'WebSocket error');
  }

  async webSocketClose(ws, code, reason) {
    this.rejectPendingForSocket(ws, 503, 'Phone disconnected');
    logEvent('ws_closed', 0, 0);
    try {
      if (code >= 1000 && code < 5000 && ![1004, 1005, 1006, 1015].includes(code)) {
        ws.close(code, reason);
      } else {
        ws.close();
      }
    } catch {
      // Outgoing close may already have been sent; runtime auto-replies on
      // compatibility dates >= 2026-04-07.
    }
    await this.scheduleHelloAlarm();
  }
}
