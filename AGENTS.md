# AGENTS.md — Contributor & AI Agent Guidelines for Solis

This repository contains **Solis** (`com.solis.sns`), an on-device Android SNS application powered by multiple LLM APIs, an on-device self-improving ranking algorithm, and an embedded MCP server for external AI agents.

## Repository Layout

- `app/src/main/java/com/solis/sns/`
  - `core/`: Encryption (`AndroidKeyStore`), media storage (EXIF stripping for user photos vs. provenance preservation for AI-generated images), notifications, and clock abstractions.
  - `data/`: Room SQLite database (`exportSchema = true`), DataStore preferences, ZIP/JSON backup export & import (`Replace All` / `Merge`), and LLM/Image/Moderation API clients, role-based routing, token estimation, and concurrency-safe budget reservation.
  - `domain/`: 4-layer safety policy and filters, post analysis, feed ranking and self-improving weight optimization, and autonomous AI simulation engine.
  - `mcp/`: Embedded MCP Streamable HTTP server (`2026-07-28`), zero-trust authentication, rate limiting, idempotency cache, audit logging, and network security watcher.
  - `ui/`: Jetpack Compose Material 3 screens (Onboarding, Home, Explore, Notifications, Profile, Compose, Post Detail, Settings, Model Role Routing, Ecosystem Customization, MCP Settings, Algorithm Insight).
- `docs/`: Detailed public user and technical documentation.
- `signing/`: Public CI/development debug keystore (`ci-debug.jks`) and signing documentation.
- `.github/workflows/`: single CI + release pipeline (`android-ci.yml`).

## Edit Locally, Verify on GitHub Actions

A local checkout is for editing only. Do not run Gradle builds, unit tests, lint, APK assembly, or signature verification locally; these are slow and are GitHub Actions' job. Finish the edits locally, push the completed unit of work, and let CI (`android-ci.yml`, which also publishes releases) run the verification:

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug assembleRelease
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

The commands above are listed for reference — they describe what CI runs, not steps to execute in a local checkout. If CI fails, fix the code locally and push again.

## Mandatory Engineering & Policy Rules

### 1. Public Documentation Hygiene (Strictly Enforced)
- **All documentation files** (`README.md`, `TERMS_OF_SERVICE.md`, `docs/*.md`, `signing/README.md`, release notes, and source code comments) **must contain ONLY public-facing product, user, and technical information**.
- **Never include** chat session transcripts, conversation history, internal discussion notes, private user details, or references to individual chat sessions in any file committed to this repository.
- **Documentation Updates Are Mandatory**: Every code change must include the corresponding documentation updates in the same change. When behaviour, UI, settings, data model, workflows, or release process change, update the relevant parts of `README.md`, `docs/*.md`, and this `AGENTS.md` together with the code — never leave documentation describing the old behaviour, and never defer the documentation update to a later commit. If a change genuinely needs no documentation update, that should be because no documented behaviour changed.

### 2. Live Verification of Provider Docs & Policies via `curl`
- Whenever updating LLM provider endpoints, model IDs, pricing presets, or provider policy rules, verify official documentation and Terms of Service directly with `curl -H "Cache-Control: no-cache"` rather than relying on cached web summaries or stale knowledge.

### 3. Provider Policy & Safety Invariants
- **Z.AI (GLM)**: Only allow the standard endpoint (`https://api.z.ai/api/paas/v4`) with a Standard API Key. Reject `/coding/` URLs (`GLM Coding Plan` is restricted to official coding tools).
- **DeepSeek**: Never assign under-18 personas (DeepSeek ToS Section 3.4(8)) and never route trolling/provocative spice archetypes to DeepSeek or OpenRouter `deepseek/*` models.
- **Google Gemini**: Never lower `safetySettings` to `BLOCK_NONE`; preserve `BLOCK_MEDIUM_AND_ABOVE`.
- **SpaceXSI (xAI / Grok)**:
  - Use `POST https://api.grok.com/v1/responses` (not deprecated Chat Completions) with `"store": false`.
  - Use `POST https://api.grok.com/v1/images/generations` for Grok Imagine image generation.
  - **Never strip embedded provenance metadata or watermarks from AI-generated images** (`saveAiGeneratedImagePreservingProvenance`). Strip EXIF only on user-uploaded human photos (`saveHumanPhotoStrippingExif`).
- **Ideogram**: Image-generation only via the official API v2 (`POST https://api.ideogram.ai/v2/image/generate/ideogram-4-6`, `Api-Key` header, multipart form). Never send the Ideogram key to a non-official host (loopback excepted for local testing), never strip provenance/watermarks from generated images, and treat HTTP 422 / `is_image_safe=false` as safety refusals for the 1-strike circuit breaker. Connection tests use `dry_run=true` (priced, not billed).
- **1-Strike Circuit Breaker**: On any `401`, `403`, or provider safety/policy refusal, immediately pause that provider without retrying to prevent account suspension and repeated policy violation fees.
- **Pre-Publish Safety Order & Safety Flags**: Posts by every author kind (human owner, autonomous AI, external MCP agent) must pass the shared safety check (`SafetyFlagService.check`: `OutputSafetyFilter`, plus `ModerationService` when configured) before they can be saved as visible. A flagged post is stored safety-hidden with a `safety_flags` record and a metadata-only flag notification (appealable, max 3 appeals) — never silently dropped, never shown in timelines/profiles/search/threads/MCP reads, and its body must never be sent to an external API as generation/analysis context. Appeal re-review never sends a locally-blocked body externally; moderation/analysis flags overturn only when the local check passes and a fresh moderation check actually ran and passed, and an unavailable re-review consumes no appeal. Resident flag reactions use metadata only (category/source/status), never the hidden body, and a flagged reaction must not queue another reaction. The settings moderation history is view-only (no unhide/delete management; appeals live on the notifications tab) and shows bodies on-device only; the settings assistant receives aggregate counts only.

### 4. Domain & Data Invariants
- **Single Human Owner**: Enforce at most one account with `isHumanOwner = true` at both the SQLite trigger level and repository/import layer.
- **Room Schema & Migrations**: Keep `exportSchema = true`; generated schemas live under `app/schemas/`. Do not generate them locally — local checkouts are edit-only. When a database change makes the generated schema differ, `android-ci.yml` regenerates it during the CI build and commits it back to the same branch automatically (`github-actions[bot]`, `[skip ci]`). This works for pull requests from branches in this repository and for direct pushes to `main`; for pull requests from forks CI cannot push, so the schema step fails and a maintainer must push the branch to this repository (or add the generated schema to the PR) instead. The automatic version bump is prepared locally in the runner before the build and committed (together with any regenerated schema, in one bot commit) only after tests, lint, and the release APK build have all succeeded, so a failed run never leaves a bumped version or a half-committed schema on `main`. Never enable `fallbackToDestructiveMigration()`; write explicit `Migration` implementations when incrementing the database version.
- **Interest Profile & Not-Interested**: Owner engagement learns a detailed profile (free topic / fixed category / category x topic composite / author) with positive and negative evidence stored separately plus per-event counts and time decay (`PersonalizationProfile`). The For You not-interested button writes a `not_interested_posts` suppression row: strong decaying exposure penalty plus reduced AI diffusion, never a hard exclusion, and undo restores the exact pre-tap affinity snapshot. Profile and suppression data are part of export/import/reset; secrets never are.
- **Instant Responders**: The rare instant-responder trait and the resident active hours are decided once at persona generation and stored fixed in `personaJson` / `activeHoursJson` (`InstantResponderPolicy`); never re-roll them per reaction. Keep spawning scarce (low probability plus population-scaled cap), at most one instant reaction per owner post, per-resident cooldown, and never instant-respond outside the fixed active hours. Instant replies still go through the normal budget/safety generation pipeline, so budget pauses mean a late or missing reply, not a bypass.
- **Repost Attribution**: Generation context must never present a resident's repost of someone else's post as the resident's own words. Split own posts from reposts (labelled with the original author) and attribute timeline/thread posts to their authors (`GenerationContext`). Trend injection must stay recent-only and age-decayed with saturated-topic exclusion (`TopicDiversity`); never inject a fixed topic into generation prompts.
- **Reasoning Effort & Cost Analytics**: User effort levels (global + per-purpose: generation / analysis / self-improvement / settings chat) live in the settings registry and are resolved by `LlmRouter`; translation to each provider's documented parameter (OpenAI `reasoning_effort`, DeepSeek/Z.AI thinking + effort, OpenRouter `reasoning.effort`, Anthropic `output_config.effort`, Gemini `thinkingConfig.thinkingLevel`, xAI `reasoning.effort`) is centralized in `ReasoningEffortMapper`. Unsupported models clamp or omit the parameter (plus HTTP 400 drop-and-retry where applicable) — never send `none`/`minimal`, and never send Z.AI `thinking.type=disabled` to forced-thinking GLM-5.3+. Verify provider effort docs with `curl` before changing the mapper. Usage logs record cache/reasoning token breakdowns and a provider snapshot for the API cost analytics screen and the settings-assistant cost summary (aggregates only, never API keys); pre-v6 rows cannot be backfilled. Current limit state (today's calls vs the daily cap, separated assistant cap, per-provider token/cost usage vs limits, and budget-cooldown pause with resume time) is built by `ApiLimitStatusBuilder` with `ApiQuotaManager`-matching counting rules and shown on the analytics screen, the provider screen, and in the assistant cost summary.
- **Settings Assistant Actions**: The assistant's structured reply may carry `actions` (currently `RUN_SELF_IMPROVEMENT`) alongside setting `changes`. Actions are validated, shown on the same confirmation card, and executed only after explicit user confirmation; self-improvement execution must report applied/skipped/failed with the reason and must never adjust settings (e.g. lowering the minimum-signal threshold) to force a run.
- **Provider Request Compatibility & Prompt Cache Shape**: OpenAI reasoning models reject `max_tokens` (use `max_completion_tokens`) and can reject sampling parameters; DeepSeek/Z.AI use `max_tokens`. Keep this in `OpenAiRequestCompat`, including the HTTP 400 unsupported-parameter retry, and verify against official docs with `curl` before changing it. Mark `cacheStablePrefix` only for large stable prefixes reused across calls (settings assistant); never add cache breakpoints/`cache_control` to one-off or per-persona prompts, where an unread cache write costs more than no cache.
- **Secret Isolation**: Never export API keys, MCP tokens/hashes, or `Device Instance ID` in data backups. Never commit private release keystores or `signing/local.keystore.properties`.
- **Signing Key Separation**: Keep `signing/ci-debug.jks` strictly for CI/PR and development testing. Official releases must resolve signing credentials from GitHub Actions Secrets (`SOLIS_RELEASE_KEYSTORE_*`) or gitignored local overrides.

### 5. CI Efficiency, Artifact Cleanup, and Automated Releases
- **Edit Locally, Push to Verify**: Keep local work to editing. Complete the edits for one unit of work in a local checkout, then push once and let GitHub Actions handle all building, testing, and linting — do not run those steps locally. Avoid pushing intermediate states commit-by-commit; batch related changes into a single push so CI runs once per completed unit of work. If an intermediate push is unavoidable, mark it `[skip ci]` as described below.
- **Run GitHub Actions Only When Needed**:
  - `android-ci.yml` ignores documentation-only changes (`*.md`, `docs/**`, `LICENSE`, `.gitignore`). Concurrency cancels superseded pull-request runs only; runs that can publish a release (push to `main`, `v*` tag, `workflow_dispatch`) queue instead of being cancelled mid-flight.
  - When making intermediate, WIP, or non-code commits that do not require CI validation, append `[skip ci]` to the commit message to avoid unnecessary workflow runs.
  - Verification and release are one workflow run on one runner: unit tests, lint, and the APK build run in a single Gradle invocation (`testDebugUnitTest lintDebug assembleRelease` for release runs, `assembleDebug` for verification-only runs), sharing the Gradle/dependency/build caches from `gradle/actions/setup-gradle`. Never reintroduce a second workflow that rebuilds the same commit for release.
- **Automated Releases**:
  - Every push to `main` is released automatically in the same `android-ci.yml` run: the workflow bumps the patch `versionName` and `versionCode` by one (locally in the runner), runs unit tests, lint, and the release APK build once, commits the bump (plus any regenerated Room schema) as `github-actions[bot]` with `[skip ci]` only after verification succeeds, then verifies the APK signature, generates SHA-256 checksums, and publishes the GitHub Release from that same build. Pull requests verify only and never release. Do not bump the version manually for ordinary changes.
  - Loop prevention: documentation-only pushes never start CI (`paths-ignore`), so they never release. Bot commits (Room schema regeneration, automatic version bumps) are pushed with `GITHUB_TOKEN` and carry `[skip ci]`, so they start neither CI nor another release; the workflow also refuses to release a bot/`[skip ci]` HEAD.
  - Manual paths still exist for exceptional cases: bump `versionName`/`versionCode` yourself and push to `main` (the workflow then releases that exact version without an extra bump), push a `v*` tag, or trigger `android-ci.yml` via `workflow_dispatch` (optional tag input). Tag/dispatch releases fail if the Room schema is out of date, because they cannot commit it back; push to `main` first in that case.
- **No Lingering APKs in GitHub Actions**:
  - Never upload APK files as GitHub Actions artifacts in `android-ci.yml`. Release APKs are published exclusively as GitHub Release assets alongside `SHA256SUMS.txt`.
  - The workflow must delete `app/build/outputs/apk/`, `release-dist/`, and any temporary keystore files in an `if: always()` cleanup step at the end of the job.
  - If an APK artifact is ever uploaded manually or by a temporary test workflow, delete it promptly via GitHub UI or `gh api -X DELETE repos/<owner>/<repo>/actions/artifacts/<id>`.

