# Solis MCP Relay — Cloudflare Workers Variant

This directory contains an optional Cloudflare Workers implementation of the Solis MCP relay. It has no npm runtime dependencies and needs no Node process or server to maintain. The Worker accepts:

- `GET /health` — unauthenticated, returns only `{"status":"ok"}`.
- `GET /relay` with `Upgrade: websocket` — phone WebSocket link.
- `POST /mcp` — agent MCP requests with Ed25519 signed-request headers plus the relay secrets.

`/relay` and `/mcp` are routed to a single fixed-name SQLite-backed Durable Object (`SolisRelayDO`, named `solis-relay`). The phone WebSocket and agent HTTP requests wait in that same Durable Object, which uses the Hibernation WebSocket API so the phone link can stay open while the object sleeps. The relay transports frames only and never replaces Solis's Ed25519, nonce, timestamp, rate-limit, or lockout verification.

For the Node.js variant and the shared protocol/security details, see [`../README.md`](../README.md).

## Prerequisites

- A Cloudflare account (the Workers Free plan works for light personal use; read [Free plan and resource limits](#free-plan-and-resource-limits) before deploying).
- Node.js 20+ and `npx` so you can run Wrangler. Wrangler is downloaded on demand by `npx wrangler`; there is no `npm install` step for this Worker.
- No plaintext relay secrets are placed in Cloudflare. Only the two SHA-256 hashes are stored as Worker secrets.

## 1. Create a Cloudflare account and log in

1. Create a Cloudflare account at <https://dash.cloudflare.com/sign-up> if you do not have one, and verify your email address.
2. From this directory, authenticate Wrangler:

```bash
cd relay/cloudflare
npx wrangler login
```

This opens a browser to authorize Wrangler against your Cloudflare account. In a headless environment, create a scoped API token in the Cloudflare dashboard and set `CLOUDFLARE_API_TOKEN` (and `CLOUDFLARE_ACCOUNT_ID` if needed) instead of using `wrangler login`.

You can check the active account at any time with `npx wrangler whoami`.

## 2. Generate two separate secrets and their SHA-256 hashes

Generate **two different** secrets: one for the phone WSS link and one for the agent HTTP API. The relay stores only their SHA-256 hashes; it fails closed if either hash is missing, invalid, or the same as the other.

```bash
PHONE_SECRET="$(openssl rand -base64 48)"
AGENT_SECRET="$(openssl rand -base64 48)"
PHONE_HASH="$(printf '%s' "$PHONE_SECRET" | sha256sum | awk '{print $1}')"
AGENT_HASH="$(printf '%s' "$AGENT_SECRET" | sha256sum | awk '{print $1}')"
echo "Phone secret (enter in Solis only): $PHONE_SECRET"
echo "Agent secret (give to agents only): $AGENT_SECRET"
echo "RELAY_PHONE_SECRET_HASH=$PHONE_HASH"
echo "RELAY_AGENT_SECRET_HASH=$AGENT_HASH"
```

On macOS, use `shasum -a 256` instead of `sha256sum`:

```bash
PHONE_HASH="$(printf '%s' "$PHONE_SECRET" | shasum -a 256 | awk '{print $1}')"
AGENT_HASH="$(printf '%s' "$AGENT_SECRET" | shasum -a 256 | awk '{print $1}')"
```

Notes:

- Secrets must be 16–512 characters without whitespace or control characters.
- Keep the plaintext phone secret private and enter it only in Solis. Give the plaintext agent secret only to agents. Never put either plaintext secret in `wrangler.toml`, git, a URL query string, or a chat message.
- The hashes are 64-character hexadecimal strings (lowercase or uppercase is accepted). Only these hashes are entered into Wrangler secrets.
- Avoid leaving secrets in shell history; clear the variables or use a secret manager when appropriate.

## 3. Deploy the Worker and set secrets (correct order)

From `relay/cloudflare`, deploy first so the Worker and Durable Object migration exist, then add the two hashes as secrets, then deploy again so the latest Worker version has both secrets available:

```bash
npx wrangler deploy
npx wrangler secret put RELAY_PHONE_SECRET_HASH
npx wrangler secret put RELAY_AGENT_SECRET_HASH
npx wrangler deploy
```

- The first `npx wrangler deploy` creates the Worker, applies the `new_sqlite_classes = ["SolisRelayDO"]` migration, and prints the deployed URL. Until both secrets are set, `/mcp` and `/relay` intentionally fail closed with `503 {"error":"Relay not configured"}` (or the WebSocket upgrade fails closed). `/health` still returns `{"status":"ok"}`.
- At each `wrangler secret put` prompt, paste only the 64-character SHA-256 hex hash. Do not paste the plaintext secret.
- Run `npx wrangler deploy` after setting or changing secrets to ensure the deployed Worker version has the current secret bindings. If your Wrangler version supports it, `npx wrangler deploy --secrets-file` can also upload secrets with the deployment.
- Never put plaintext secrets, hashes, or `account_id` in `wrangler.toml` (the file is committed to git). Secrets belong only in `wrangler secret put` or the Cloudflare dashboard. `.wrangler/`, `.dev.vars`, `.dev.vars.*`, `.env`, and `.env.*` are gitignored.
- `workers_dev = true` in `wrangler.toml` publishes the Worker at `https://solis-mcp-relay.<your-subdomain>.workers.dev`. A custom domain can be attached later in the Cloudflare dashboard under the Worker's **Settings → Domains & Routes**.
- Optional: to restrict the relay to one phone, set the non-secret `RELAY_INSTANCE_ID` in the `[vars]` section of `wrangler.toml` (or in the dashboard), for example:

```toml
[vars]
RELAY_INSTANCE_ID = "solis_inst_<YOUR_INSTANCE_ID>"
```

Then redeploy with `npx wrangler deploy`. Without `RELAY_INSTANCE_ID`, any phone that knows the phone secret and its own instance ID can connect, and agents must still target the matching `X-Solis-Instance-Id`.

Verify the deployment with:

```bash
curl https://solis-mcp-relay.<your-subdomain>.workers.dev/health
# {"status":"ok"}
```

## 4. Configure Solis and the agent

In Solis:

1. Open **MCP連携設定** (MCP settings) and choose **リレー中継（WSS・VPN不要）** (relay mode).
2. Enter the phone relay URL: `wss://solis-mcp-relay.<your-subdomain>.workers.dev/relay`.
   - `wss://` is required; userinfo, query strings, and fragments are rejected.
   - The path must be `/relay`.
3. Enter the **phone secret** (the plaintext value whose hash you set as `RELAY_PHONE_SECRET_HASH`), save, and enable the MCP server.
   - The phone secret is stored encrypted on-device, never included in exports or the settings assistant, and is cleared when the relay URL host changes or settings are imported.
   - The Android client reconnects with exponential backoff + jitter (max 60 s). Only fatal hello errors (`4001` wrong secret, `4003` instance denied) stop retrying; rate-limit/timeout/protocol/HTTP errors retry.

For agents:

- Endpoint: `https://solis-mcp-relay.<your-subdomain>.workers.dev/mcp`.
- Send the normal Ed25519 signed-request headers (`X-Solis-Instance-Id`, `X-Solis-Agent-Id`, `X-Solis-Timestamp`, `X-Solis-Nonce`, `X-Solis-Signature`) **plus** `X-Solis-Relay-Secret: <agent secret>`.
- Requests carrying an `Origin` header are rejected with `403` (the phone also rejects `Origin` independently).
- Only `Content-Type` and the known signed-request headers are forwarded; `Cookie`, `Authorization`, `X-Solis-Relay-Secret`, and arbitrary `X-Solis-*` headers are dropped. The request body is forwarded byte-exact as Base64, so Solis verifies the Ed25519 signature over the exact body bytes.

## 5. Updating secrets, instance ID, and local development

- **Rotate a secret:** generate a new secret and hash, run `npx wrangler secret put <NAME>` with the new 64-character hash, then `npx wrangler deploy`. Then update Solis (phone secret) or each agent (agent secret). Both secrets must remain distinct; equal hashes are rejected.
- **Change `RELAY_INSTANCE_ID`:** edit `[vars]` in `wrangler.toml` or the dashboard, then run `npx wrangler deploy`.
- **Delete a secret:** `npx wrangler secret delete <NAME>` followed by `npx wrangler deploy`; the relay then fails closed with `503 Relay not configured`.
- **Local development:** create `relay/cloudflare/.dev.vars` (gitignored) with local-only hash values:

```dotenv
RELAY_PHONE_SECRET_HASH=<local-phone-sha256-hex>
RELAY_AGENT_SECRET_HASH=<local-agent-sha256-hex>
# RELAY_INSTANCE_ID=solis_inst_local
```

Then run `npx wrangler dev` from `relay/cloudflare`. Never commit `.dev.vars` or `.env`, and never use production plaintext secrets for local tests.

## 6. Limits and deployment behavior

The Worker applies the same application limits as the Node relay:

- Request body: 4 MiB, enforced before and while reading the body.
- Frames: 8 MiB outbound request frame and 8 MiB incoming text frame; pre-hello frame 16 KiB.
- Per-instance in-flight requests: 8 (reserved before reading the body).
- Response timeout: 30 seconds (`504 Gateway Timeout`).
- Connection limits: 64 total, 8 per client IP; hello timeout 10 seconds.
- Rate limits: 10 authentication failures per minute per IP, 120 requests per minute per IP for authenticated agent requests (correct secrets still clear/recover from the failure bucket).
- Client IP source: `CF-Connecting-IP` only. `RELAY_TRUSTED_PROXY_HOPS` is not used in the Workers variant.
- Logs: structured `ts`, `event`, `status`, `size` only — never bodies, secrets, signatures, or nonces.

### Free plan and resource limits

Read Cloudflare's current pricing and limits pages before relying on the Free plan. At the time of this audit, the relevant Workers Free limits include:

- **100,000 requests per day** (account-wide, reset at **00:00 UTC**).
- **10 ms CPU time per invocation** (Paid plan defaults to 30 seconds, configurable).
- SQLite-backed Durable Objects on Free: **100,000 requests/day**, **13,000 GB-s duration/day**, **5,000,000 SQLite rows read/day**, **100,000 SQLite rows written/day**, and **5 GB** stored data.
- Exceeding a daily limit causes further Worker/Durable Object operations to fail until the **00:00 UTC** reset (for example Cloudflare `1027`/limit errors or SQLite errors). There is no automatic capacity upgrade.

This relay writes to its `rate_limits` SQLite table on **every authenticated request and every authentication failure** (`putRateEntry`), so normal traffic and failed-auth floods consume the SQLite rows-written budget. In addition, request/response bodies up to 4 MiB are copied and Base64-encoded/decoded in JavaScript; this can exceed the Free plan's **10 ms CPU** limit and fail with `1102` (Worker exceeded CPU time limit), even though the application allows 4 MiB. For public exposure or larger payloads, use the Workers Paid plan (or the Node relay) and/or lower the configured body limits. Check the official Cloudflare pricing/limits documentation for current numbers.

### Frame receipt limitation (Workers platform)

Cloudflare's WebSocket runtime can deliver a message of up to **32 MiB** to the `webSocketMessage` handler before this Worker can inspect it. The 8 MiB frame limit and the 16 KiB pre-hello limit are checked only **after the full message has been received** (`relay-do.mjs` `webSocketMessage`), unlike the Node relay which sets `maxPayload: 8 MiB` at the WebSocket server. An unauthenticated client can therefore send a large frame (up to the platform cap and the connection limits) before being closed with `1009`, transiently consuming CPU/memory. The connection limits (64 total, 8 per IP) and hello timeout still apply; consider additional Cloudflare WAF/edge rate limiting if exposed to hostile traffic.

## 7. Differences from the Node relay

- **Single Durable Object:** all phone links and agent requests are serialized through one fixed-name SQLite-backed Durable Object (`solis-relay`). It uses the Hibernation WebSocket API (`ctx.acceptWebSocket`); per-connection IP/hello/authenticated-instance state is stored with `serializeAttachment` (never any secret), so the object can hibernate while the phone connection stays open. Corrupt/missing attachments fail closed (`rejected: true`). When a phone reconnects for the same instance, pending requests to the old socket fail with `503 Phone reconnected`, the old attachment is saved with `rejected: true`, and the old socket is closed with `4000 Replaced`.
- **Heartbeat:** the Android client sends WebSocket protocol ping control frames (OkHttp `pingInterval` is 20 seconds). The Cloudflare runtime answers protocol pings with pong automatically without waking a hibernating Durable Object, so no JavaScript ping loop and no `setWebSocketAutoResponse` text pair are needed.
- **Hello timeout:** the 10-second hello deadline is stored in the attachment and enforced by a Durable Object alarm, which still fires after hibernation. Close codes match the Node relay (`4001`, `4003`, `4008`, `4029`, `4400`, `1009`, `1013`, `4000`).
- **Rate limits:** per-IP request windows and authentication-failure buckets are stored in Durable Object SQLite storage and survive hibernation. A correct phone or agent secret is still accepted even while a failure bucket is full (and clears it). The client IP is always `CF-Connecting-IP`; `RELAY_TRUSTED_PROXY_HOPS` is not used.
- **In-flight limit:** the 8 concurrent requests per instance limit is tracked in memory while an HTTP request awaits the phone's response (which keeps the object active). If the object restarts, those in-flight HTTP requests fail and the in-memory counters reset rather than leaking.
- **Platform-managed HTTP settings:** Node's HTTP header/keep-alive/max-connection settings are handled by Cloudflare's edge in the Workers variant; the 30-second relay response timeout (`504`), body/frame limits, IP rate limits, and hello timeout still apply. There is no explicit application-level request-body read timeout in the Workers variant; it relies on Cloudflare's platform timeouts.

## 8. Residual risk

- **Request integrity (protected):** MCP requests are protected by Solis's Ed25519 verification of the exact body bytes and signed headers, so a compromised relay or Worker cannot forge or tamper with requests sent to the phone.
- **Response integrity (not protected):** MCP responses from the phone are not signed in this release. A compromised relay or Worker can drop, alter, or fabricate responses returned to an agent. Treat the relay host as trusted for response delivery integrity, or keep using direct tailnet mode when that matters.
- **Confidentiality (relay trusted):** the relay terminates TLS and forwards frames/HTTP bytes, so the relay operator can read the phone and agent relay secrets at handshake/header time and can read MCP request and response bodies. In this Cloudflare variant, the Cloudflare account and edge infrastructure are part of that trusted boundary. Ed25519 protects request authentication and integrity, not confidentiality from the relay/Cloudflare. Do not send MCP payloads you are unwilling to expose to the relay operator (or Cloudflare); use direct tailnet mode if that trust is not acceptable.

## 9. Troubleshooting

Use `npx wrangler tail` to follow structured Worker logs (only `ts`, `event`, `status`, `size` are logged; never bodies or secrets). Check `npx wrangler whoami` and `npx wrangler deployments list` if commands target the wrong account or an old deployment.

| Symptom | Likely cause | Action |
|---|---|---|
| `503 {"error":"Relay not configured"}` | One/both secret hashes missing, invalid, or equal | Set both 64-char hex hashes with `npx wrangler secret put`, ensure they differ, then `npx wrangler deploy` |
| `/health` unreachable or wrong URL | Wrong workers.dev subdomain, custom domain route not configured, or Worker not deployed | Copy the URL printed by `wrangler deploy`; check dashboard Domains & Routes |
| `401 Unauthorized` on `/mcp` | Wrong agent secret or phone secret used for agent API | Use the plaintext secret whose SHA-256 is `RELAY_AGENT_SECRET_HASH`; re-check hash generation |
| WebSocket close `4001 Unauthorized` | Wrong phone secret, or agent secret supplied as phone secret | Re-enter the phone secret in Solis; only the phone secret is valid on `/relay` hello |
| `403 Instance not allowed` or close `4003` | `RELAY_INSTANCE_ID` does not match the phone/agent `X-Solis-Instance-Id` | Correct `[vars]` and redeploy, or use the matching device instance ID |
| `429 Too many failed authentication attempts` or close `4029` | More than 10 authentication failures/min from the IP | Wait for the 60-second window; a correct secret still succeeds and clears the bucket |
| `429 Rate limit exceeded` | More than 120 authenticated requests/min from the IP | Wait for the window to reset; check for a retry loop |
| `429 Too many failed authentication attempts; temporarily locked out` with `Retry-After` | Phone-side signed-auth lockout (5 failures, 10 minutes), forwarded from the phone | Wait `Retry-After` seconds; re-registering the public key in the app clears the unknown-agent lockout, and the Agent ID is deterministic per public key |
| `429 Too many concurrent requests for this instance` | More than 8 in-flight requests for the instance | Reduce agent concurrency; wait for responses/timeouts |
| `503 Phone not connected` / close `4000` replacement | Phone MCP server not enabled/connected, wrong path `/relay`, or another connection with the same instance replaced it | Enable relay mode in Solis; verify URL ends in `/relay`; check only one phone uses the instance ID |
| WebSocket close `4008 Hello timeout` | Hello frame not sent within 10 s or exceeds 16 KiB | Check network latency and client hello handling |
| WebSocket close `1013 Too many connections` | 64 total or 8 per IP active connections | Close stale clients; avoid many phones behind one NAT IP |
| `413 Payload Too Large` / close `1009 Frame too large` | Request body >4 MiB, frame >8 MiB, or pre-hello frame >16 KiB | Reduce request/response size; note Workers can deliver larger frames before rejecting (see limitation above) |
| `504 Gateway Timeout` | Phone did not respond within 30 s | Check phone connectivity/MCP handler latency; retry |
| `1102 Worker exceeded CPU time limit` or sudden failures at a UTC day boundary | Free plan 10 ms CPU exceeded, or daily Free plan limits exhausted | Use smaller payloads or Paid plan; check Cloudflare dashboard metrics and wait for 00:00 UTC reset if a daily quota was hit |
| Secret change not taking effect | Worker version not redeployed | Run `npx wrangler deploy` after `wrangler secret put`; verify the URL/Worker name |
| `wrangler secret put` fails before first deploy | Worker does not exist yet on some Wrangler versions | Run `npx wrangler deploy` first, then set secrets and deploy again |

## 10. Tests

The pure-logic tests need no dependency installation and are also run in CI:

```bash
cd relay/cloudflare
node --test
```

They cover hashing/timing-safe compare, distinct phone/agent hash enforcement, header filtering, rate windows, UTF-8 frame sizing, Base64 byte exactness, status normalization, and config parsing. Durable Object integration behavior (hibernation, alarms, connection replacement, SQLite persistence) is not covered by these unit tests; use `npx wrangler dev` for local end-to-end checks.
