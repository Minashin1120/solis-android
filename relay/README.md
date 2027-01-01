# Solis MCP Relay Server

`solis-mcp-relay` is an optional relay for **MCP relay mode** in Solis. The Android phone opens an outbound WSS connection to the relay, so the app does not need Tailscale/VPN or an inbound port. External agents keep using Streamable HTTP MCP (`POST /mcp`) with Ed25519 signed requests; the relay transports frames only and never replaces Solis's signature, nonce, timestamp, or rate-limit verification.

This directory contains the Node.js relay (`server.mjs`). An equivalent Cloudflare Workers variant lives in `relay/cloudflare/`; see [Cloudflare Workers variant](#cloudflare-workers-variant-relaycloudflare) below.

Node.js relay requirements: Node.js 20+ and the single dependency `ws`.

## Setup

```bash
cd relay
npm ci --omit=dev
```

Generate **two separate** secrets: one for the phone WSS link and one for agents. The server stores **only their SHA-256 hashes** in `RELAY_PHONE_SECRET_HASH` and `RELAY_AGENT_SECRET_HASH`; the plaintext phone secret is entered in Solis only, and the plaintext agent secret is sent by agents in `X-Solis-Relay-Secret`. An agent secret cannot authenticate the phone WebSocket link or replace the phone connection. The two hashes must differ; if they are missing, invalid, or equal, the relay fails closed at startup.

```bash
PHONE_SECRET="$(openssl rand -base64 48)"
AGENT_SECRET="$(openssl rand -base64 48)"
PHONE_HASH="$(printf '%s' "$PHONE_SECRET" | sha256sum | awk '{print $1}')"
AGENT_HASH="$(printf '%s' "$AGENT_SECRET" | sha256sum | awk '{print $1}')"
echo "Phone secret (enter in Solis only): $PHONE_SECRET"   # keep private
echo "Agent secret (give to agents only): $AGENT_SECRET"   # keep private
echo "RELAY_PHONE_SECRET_HASH=$PHONE_HASH"                 # configure on the relay server only
echo "RELAY_AGENT_SECRET_HASH=$AGENT_HASH"                 # configure on the relay server only
```

Secrets must be 16–512 characters without whitespace or control characters.

## Environment variables

| Variable | Required | Description |
|---|---|---|
| `PORT` | No | Listen port (default `18765`). The server always binds `127.0.0.1`; put a TLS reverse proxy in front of it. |
| `RELAY_PHONE_SECRET_HASH` | Yes | 64-character hex SHA-256 of the phone-only relay secret. Startup fails when missing or invalid. |
| `RELAY_AGENT_SECRET_HASH` | Yes | 64-character hex SHA-256 of the agent-only relay secret. Startup fails when missing or invalid. |
| `RELAY_TRUSTED_PROXY_HOPS` | No | Number of trusted reverse-proxy hops (default `0`; 0–10). When > 0, the client IP is taken from `X-Forwarded-For` counting from the right (`hops`-th from right, 1-based), e.g. `1` for Apache only, `2` for Cloudflare + Apache. |
| `RELAY_INSTANCE_ID` | No | When set, only the phone with this `X-Solis-Instance-Id` / `hello.instanceId` may connect or be targeted. |

Example: `RELAY_PHONE_SECRET_HASH=<phone hash> RELAY_AGENT_SECRET_HASH=<agent hash> RELAY_TRUSTED_PROXY_HOPS=2 RELAY_INSTANCE_ID=solis_inst_<id> PORT=18765 node server.mjs`

`RELAY_TRUSTED_PROXY_HOPS` must match your actual proxy chain exactly. With Cloudflare in front of Apache, both proxies append an address and the phone/agent IP is `2` entries from the right, so set `2`. With Apache only (no CDN), use `1`. Keep the default `0` only when Node is reached directly without a reverse proxy. Never trust client-supplied `X-Forwarded-For` with an incorrect hop count; see the Apache + Cloudflare example below.

## Protocol summary

- Phone link: WSS WebSocket on `/relay` only. The first frame must be `{"type":"hello","instanceId":"...","secret":"<phone secret>"}` and must be at most 16 KiB. Wrong/missing phone secret closes the socket with `4001`; repeated auth failures are rate-limited per client IP and then close with `4029` (retryable), but a **correct** phone secret is always accepted even while the failure bucket is full, so a third-party flood cannot permanently stop legitimate reconnects. Malformed/protocol frames use `4400`; no hello within 10 seconds closes with `4008`. The server pings every 30 seconds and terminates unresponsive sockets.
- Agent link: `POST /mcp` with `X-Solis-Relay-Secret` (agent secret, compared by SHA-256 + `timingSafeEqual`) and `X-Solis-Instance-Id`. Requests carrying an `Origin` header are rejected with `403` (the phone also rejects `Origin` independently). Only the known signed-request headers (`X-Solis-Instance-Id`, `X-Solis-Agent-Id`, `X-Solis-Timestamp`, `X-Solis-Nonce`, `X-Solis-Signature`) and `Content-Type` are forwarded to the phone; `Cookie`, `Authorization`, the relay secret, and arbitrary `X-Solis-*` headers are dropped. The request body is forwarded as untouched Base64 bytes together with an id. A phone response frame may carry `retryAfterSec` on a `429` (phone-side auth lockout); the relay validates it as a bounded integer (1-3600) and returns it as the `Retry-After` header, ignoring it on any other status.
- Phone link response: `{"type":"response","id":"...","status":200,"bodyBase64":"..."}` is returned to the waiting HTTP client with the same status and byte-exact body.
- Limits: 4 MiB request body, 8 MiB frame, 16 KiB pre-hello frame, per-IP request/auth rate limits, 8 concurrent in-flight requests per instance (checked before reading the body), 30 second response timeout (`504`), 64 connections total and 8 per IP, 10 second hello timeout, explicit HTTP header/request/keep-alive timeouts.
- `GET /health` is unauthenticated and returns only `{"status":"ok"}`.
- Logs contain time, event type, status, and size only — never request bodies, secrets, signatures, or nonces.
- Host header validation is intentionally exempted for relay transport because the HTTP `Host` is the relay domain and is not part of the signed canonical string; the phone verifies Origin, instance, agent key, timestamp, nonce, and Ed25519 signature.

### Residual risk (response integrity)

The relay protects the request path: the phone verifies Solis's Ed25519 request signature over the exact body bytes and signed headers, so a compromised relay cannot forge or tamper with MCP **requests** sent to the phone. MCP **responses** from the phone are not signed in this release; a compromised relay can drop, alter, or fabricate responses returned to an agent. Treat the relay host as trusted for response delivery integrity, or keep using direct tailnet mode when that matters.

**Confidentiality trust boundary**: the relay terminates TLS and forwards frames/HTTP bytes, so the relay operator can read the phone/agent relay secrets at handshake/header time (`hello.secret`, `X-Solis-Relay-Secret`) and can read MCP request and response bodies. Ed25519 protects request authentication and integrity, not confidentiality from the relay; use direct tailnet mode if that trust is not acceptable.

## Cloudflare Workers variant (`relay/cloudflare/`)

`relay/cloudflare/` is an optional Cloudflare Workers implementation of the same relay, with no npm dependencies and no Node process to run. Full per-user deployment, secret generation, app/agent configuration, secret rotation, free-plan notes, and troubleshooting instructions are in [`cloudflare/README.md`](cloudflare/README.md). The Worker accepts `/relay` (WebSocket upgrade), `/mcp` (`POST`), and `/health` (`GET`), and routes `/relay` and `/mcp` to a single fixed-name SQLite-backed Durable Object (`SolisRelayDO`, named `solis-relay`). The phone WebSocket and agent HTTP requests wait in that same Durable Object.

### Setup and deployment (summary)

```bash
cd relay/cloudflare
npx wrangler login
npx wrangler deploy
npx wrangler secret put RELAY_PHONE_SECRET_HASH
npx wrangler secret put RELAY_AGENT_SECRET_HASH
npx wrangler deploy
```

Generate the two **different** secrets and their SHA-256 hashes as shown in [Setup](#setup) above (macOS: use `shasum -a 256`). Enter **only the 64-character lowercase/uppercase SHA-256 hex hashes** when `wrangler secret put` prompts; never put plaintext secrets, hashes, or an `account_id` in `wrangler.toml`. Both secret variables are required and must be distinct; if either is missing, invalid, or equal to the other, the relay fails closed and accepts no phone or agent authentication. The first `wrangler deploy` creates the Worker and Durable Object migration; until the secrets are set the relay returns `503 Relay not configured`, which is expected, so redeploy after adding the secrets. Optionally set a non-secret `RELAY_INSTANCE_ID` in `[vars]` in `wrangler.toml` (or the Cloudflare dashboard) and redeploy to allow only one device instance.

`wrangler.toml` sets `workers_dev = true`, so `wrangler deploy` publishes at `https://solis-mcp-relay.<your-subdomain>.workers.dev` (a custom domain can be attached in Cloudflare). The first deploy applies the Durable Object migration `new_sqlite_classes = ["SolisRelayDO"]`. `compatibility_date` is `2026-12-22`. `.wrangler/`, `.dev.vars`, `.dev.vars.*`, `.env`, and `.env.*` are gitignored; `.dev.vars` can hold local-development hash values for `npx wrangler dev` and must never be committed.

Then use:

- Phone relay URL: `wss://solis-mcp-relay.<your-subdomain>.workers.dev/relay` with the **phone secret** in Solis **MCP連携設定 → リレー中継（WSS・VPN不要）**.
- Agent endpoint: `https://solis-mcp-relay.<your-subdomain>.workers.dev/mcp` with the **agent secret** in `X-Solis-Relay-Secret` and the normal signed-request headers plus `X-Solis-Instance-Id`.

### Differences from the Node relay

- **Single Durable Object**: all phone links and agent requests are serialized through one fixed-name Durable Object (`solis-relay`). It uses the Hibernation WebSocket API (`ctx.acceptWebSocket`): per-connection IP/hello/authenticated-instance state is stored with `serializeAttachment` (never any secret), so the object can hibernate while the phone connection stays open. Missing/corrupt attachments fail closed. When a phone reconnects for the same instance, the old attachment is saved with `rejected: true` before the old socket is closed with `4000 Replaced`.
- **Heartbeat**: the Android client sends WebSocket protocol ping control frames (OkHttp `pingInterval` is 20 seconds). The Cloudflare runtime answers protocol pings with pong automatically without waking a hibernating Durable Object, so no JavaScript ping loop is needed and no `setWebSocketAutoResponse` text pair is configured.
- **Hello timeout**: the 10-second hello deadline is stored in the WebSocket attachment and enforced by a Durable Object alarm, which still fires after hibernation. The same close codes as the Node relay are used (`4001`, `4003`, `4008`, `4029`, `4400`, `1009`, `1013`, `4000`).
- **Rate limits**: per-IP request windows and authentication-failure buckets are stored in Durable Object SQLite storage, so they survive hibernation. A correct phone or agent secret is still accepted even when the failure bucket is full (and clears it). The client IP is always `CF-Connecting-IP`; `RELAY_TRUSTED_PROXY_HOPS` is not used.
- **In-flight limit**: the 8 concurrent requests per instance limit is checked before reading the body and tracked in memory. An HTTP request waiting for the phone's response keeps the Durable Object active (no hibernation while in flight); if the object restarts, those HTTP requests fail and the in-memory slots reset rather than leaking. The 4 MiB body limit is enforced while streaming the request body, and the 8 MiB frame limit is enforced on outbound frames and incoming text frames.
- **Connection limits**: 64 total and 8 per IP are tracked from active WebSocket attachments. Connection count replacement marks the old attachment rejected before closing.
- **Frame receipt limitation**: Cloudflare's WebSocket runtime can deliver a message of up to 32 MiB to the handler before this Worker checks the 8 MiB frame / 16 KiB pre-hello limits, so an unauthenticated client can send a large frame before being closed with `1009`. The Node relay sets `maxPayload: 8 MiB` at the WebSocket server. Connection limits and the 10-second hello timeout still apply; add Cloudflare WAF/edge limits if exposed to hostile traffic.
- **Free plan and resource limits**: Workers Free has daily limits (at audit time: 100,000 requests/day account-wide, 10 ms CPU per invocation, SQLite rows read 5,000,000/day, SQLite rows written 100,000/day, duration 13,000 GB-s/day, 5 GB storage), resetting at 00:00 UTC; exceeding them makes operations fail until the reset. This relay writes to the `rate_limits` SQLite table on every authenticated request and authentication failure, consuming rows-written budget, and Base64 processing of up to 4 MiB bodies can exceed the 10 ms CPU limit (`1102`). Use the Paid plan for public exposure/larger payloads and check Cloudflare's current pricing/limits pages. See [`cloudflare/README.md`](cloudflare/README.md) for details.
- **Platform-managed HTTP settings**: Node's HTTP header/keep-alive/max-connection server settings are handled by Cloudflare's edge in the Workers variant; the 30-second relay response timeout (`504`), request body/frame sizes, IP rate limits, and hello timeout still apply. The Workers variant has no explicit application-level request-body read timeout and relies on platform timeouts.
- **Logs**: the same structured fields (`ts`, `event`, `status`, `size`) are emitted and bodies, secrets, signatures, and nonces are never logged.

### Residual risk (same as Node relay)

MCP **requests** are protected by Solis's Ed25519 verification of the exact body bytes and signed headers, so a compromised relay or Worker cannot forge or tamper with requests sent to the phone. MCP **responses** from the phone are not signed in this release; a compromised relay or Worker can drop, alter, or fabricate responses returned to an agent. Treat the relay host as trusted for response delivery integrity, or keep using direct tailnet mode when that matters.

**Confidentiality trust boundary**: the relay terminates TLS and forwards frames/HTTP bytes, so the relay operator can read the phone/agent relay secrets at handshake/header time and can read MCP request and response bodies. For the Cloudflare Workers variant, the Cloudflare account and edge are part of that trusted boundary. Ed25519 protects request authentication and integrity, not confidentiality from the relay/Cloudflare; use direct tailnet mode if that trust is not acceptable.

## Reverse proxy (Apache, and Apache + Cloudflare)

The relay is bound to `127.0.0.1` and terminates HTTPS/WSS externally through a reverse proxy. Use `https://relay.example.com/relay` only as an example; use your own domain.

```apache
# Required modules: proxy, proxy_http, proxy_wstunnel, remoteip, ssl, headers
<VirtualHost *:443>
    ServerName relay.example.com
    SSLEngine on
    SSLCertificateFile /etc/letsencrypt/live/relay.example.com/fullchain.pem
    SSLCertificateKeyFile /etc/letsencrypt/live/relay.example.com/privkey.pem

    ProxyPreserveHost On
    RequestHeader set X-Forwarded-Proto "https"

    # Agent MCP requests (streaming request body disabled for immediate forwarding)
    ProxyPass /mcp http://127.0.0.1:18765/mcp disablereuse=On flushpackets=on
    ProxyPassReverse /mcp http://127.0.0.1:18765/mcp

    # Phone WSS connection
    RewriteEngine On
    RewriteCond %{HTTP:Upgrade} =websocket [NC]
    RewriteRule ^/relay$ ws://127.0.0.1:18765/relay [P,L]
    ProxyPass /relay http://127.0.0.1:18765/relay upgrade=websocket
    ProxyPassReverse /relay http://127.0.0.1:18765/relay
</VirtualHost>
```

### Apache only (`RELAY_TRUSTED_PROXY_HOPS=1`)

Apache's `mod_proxy_http` appends the actual TCP client address to `X-Forwarded-For`, so the rightmost entry (1st from right) is the client IP. Run the relay with `RELAY_TRUSTED_PROXY_HOPS=1`.

### Cloudflare + Apache (`RELAY_TRUSTED_PROXY_HOPS=2`)

Cloudflare sets the client address and Apache appends the Cloudflare edge address; the actual client IP is the 2nd entry from the right. Run the relay with `RELAY_TRUSTED_PROXY_HOPS=2`. Do not put a client-controlled `X-Forwarded-For` value to the right of these trusted entries; keep Apache as the only process allowed to reach `127.0.0.1:18765`.

Set the phone's relay URL to `wss://relay.example.com/relay` and enter the **phone secret** in Solis. The agent posts signed MCP requests to `https://relay.example.com/mcp` with the **agent secret** in `X-Solis-Relay-Secret` and `X-Solis-Instance-Id` in addition to the normal signed-request headers. Never put secrets in a URL query string or commit them to the repository.

## systemd unit example

```ini
[Unit]
Description=Solis MCP Relay
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/solis-relay
ExecStart=/usr/bin/node /opt/solis-relay/server.mjs
# Put secrets in a root/service-only EnvironmentFile (chmod 600) instead of a world-readable unit file:
EnvironmentFile=/etc/solis-relay/relay.env
NoNewPrivileges=true
PrivateTmp=true
User=solis-relay
Group=solis-relay

[Install]
WantedBy=multi-user.target
```

Example `/etc/solis-relay/relay.env` (chmod 600, owner root or the service user):

```dotenv
PORT=18765
RELAY_PHONE_SECRET_HASH=<phone-secret-sha256-hex>
RELAY_AGENT_SECRET_HASH=<agent-secret-sha256-hex>
RELAY_TRUSTED_PROXY_HOPS=2
# RELAY_INSTANCE_ID=solis_inst_replace_with_your_instance_id
```

Also make sure the reverse proxy/CDN access logs do not record authentication headers (`X-Solis-Relay-Secret`).

## Tests

Node relay tests:

```bash
cd relay
npm ci
node --test
```

Cloudflare Workers pure-logic tests need no dependency installation and are also run in CI:

```bash
cd relay/cloudflare
node --test
```
