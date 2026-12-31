# Solis MCP Relay Server

`solis-mcp-relay` is an optional Node.js relay for **MCP relay mode** in Solis. The Android phone opens an outbound WSS connection to the relay, so the app does not need Tailscale/VPN or an inbound port. External agents keep using Streamable HTTP MCP (`POST /mcp`) with Ed25519 signed requests; the relay transports frames only and never replaces Solis's signature, nonce, timestamp, or rate-limit verification.

Requirements: Node.js 20+ and the single dependency `ws`.

## Setup

```bash
cd relay
npm ci --omit=dev
```

Generate **two separate** secrets: one for the phone WSS link and one for agents. The server stores **only their SHA-256 hashes** in `RELAY_PHONE_SECRET_HASH` and `RELAY_AGENT_SECRET_HASH`; the plaintext phone secret is entered in Solis only, and the plaintext agent secret is sent by agents in `X-Solis-Relay-Secret`. An agent secret cannot authenticate the phone WebSocket link or replace the phone connection.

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
- Agent link: `POST /mcp` with `X-Solis-Relay-Secret` (agent secret, compared by SHA-256 + `timingSafeEqual`) and `X-Solis-Instance-Id`. Requests carrying an `Origin` header are rejected with `403` (the phone also rejects `Origin` independently). Only the known signed-request headers (`X-Solis-Instance-Id`, `X-Solis-Agent-Id`, `X-Solis-Timestamp`, `X-Solis-Nonce`, `X-Solis-Signature`) and `Content-Type` are forwarded to the phone; `Cookie`, `Authorization`, the relay secret, and arbitrary `X-Solis-*` headers are dropped. The request body is forwarded as untouched Base64 bytes together with an id.
- Phone link response: `{"type":"response","id":"...","status":200,"bodyBase64":"..."}` is returned to the waiting HTTP client with the same status and byte-exact body.
- Limits: 4 MiB request body, 8 MiB frame, 16 KiB pre-hello frame, per-IP request/auth rate limits, 8 concurrent in-flight requests per instance (checked before reading the body), 30 second response timeout (`504`), 64 connections total and 8 per IP, 10 second hello timeout, explicit HTTP header/request/keep-alive timeouts.
- `GET /health` is unauthenticated and returns only `{"status":"ok"}`.
- Logs contain time, event type, status, and size only — never request bodies, secrets, signatures, or nonces.
- Host header validation is intentionally exempted for relay transport because the HTTP `Host` is the relay domain and is not part of the signed canonical string; the phone verifies Origin, instance, agent key, timestamp, nonce, and Ed25519 signature.

### Residual risk (response integrity)

The relay protects the request path: the phone verifies Solis's Ed25519 request signature over the exact body bytes and signed headers, so a compromised relay cannot forge or tamper with MCP **requests** sent to the phone. MCP **responses** from the phone are not signed in this release; a compromised relay can drop, alter, or fabricate responses returned to an agent. Treat the relay host as trusted for response delivery integrity, or keep using direct tailnet mode when that matters.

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

```bash
npm ci
node --test
```
