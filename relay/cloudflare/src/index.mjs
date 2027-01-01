import { RELAY_OBJECT_NAME, MCP_PROTOCOL_VERSION } from './pure.mjs';

export { SolisRelayDO } from './relay-do.mjs';

function jsonResponse(status, body, { includeMcpHeaders = true } = {}) {
  const bytes = new TextEncoder().encode(JSON.stringify(body));
  const headers = { 'Content-Type': 'application/json; charset=utf-8' };
  if (includeMcpHeaders) headers['MCP-Protocol-Version'] = MCP_PROTOCOL_VERSION;
  return new Response(bytes, { status, headers });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const method = (request.method ?? 'GET').toUpperCase();

    if (url.pathname === '/health') {
      if (method !== 'GET') {
        return jsonResponse(405, { error: 'Method Not Allowed' }, { includeMcpHeaders: false });
      }
      return new Response('{"status":"ok"}', {
        status: 200,
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
      });
    }

    if (url.pathname !== '/relay' && url.pathname !== '/mcp') {
      return jsonResponse(404, { error: 'Not Found' });
    }

    if (!env.RELAY_DO) {
      return jsonResponse(503, { error: 'Relay not configured' });
    }
    const id = env.RELAY_DO.idFromName(RELAY_OBJECT_NAME);
    const stub = env.RELAY_DO.get(id);
    return stub.fetch(request);
  },
};
