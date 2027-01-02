# Changelog

リリースノートはMarkdown形式で、絵文字は使わない。各リリースは次のテンプレートで記録する。

## v1.0.45
weight AI For You ranking by per-resident reaction probability

### 詳細
- feat: weight AI For You ranking by per-resident reaction probability

## v1.0.44
reach 6h analysis retry cap and cover schema v16 migration

### 詳細
- fix: reach 6h analysis retry cap and cover schema v16 migration
- fix: queue failed post analysis for bounded retry with notification

## v1.0.43
exempt free OpenAI Moderation from budget pauses

### 詳細
- fix: exempt free OpenAI Moderation from budget pauses

## v1.0.42
unify budget pause checks, add provider failover, and self-heal on startup/routing

### 詳細
- fix: unify budget pause checks, add provider failover, and self-heal on startup/routing

## v1.0.41
keep required meta-element prohibition terms in SafetyConstitution

### 詳細
- fix: keep required meta-element prohibition terms in SafetyConstitution
- fix: clarify post addressing context and prevent internal meta-term leaks

## v1.0.40
cover moderationFallbackModelConfigId in ExtendedSettingsTest

### 詳細
- test: cover moderationFallbackModelConfigId in ExtendedSettingsTest
- fix: fix compile errors in ReportService appeal review and ModelRoleRoutingManager hook
- fix: resolve 24h audit findings across export, safety, moderation fallback, reports, feed, update, and docs

## v1.0.39
implement audit tallies in FakeMcpDao

### 詳細
- fix: implement audit tallies in FakeMcpDao

## v1.0.38
match provider presets in settings search

### 詳細
- fix: match provider presets in settings search

## v1.0.37
tell settings assistant about registerable provider presets

### 詳細
- fix: tell settings assistant about registerable provider presets

## v1.0.36
tolerate uninitialized WorkManager when scheduling budget heal

### 詳細
- fix: tolerate uninitialized WorkManager when scheduling budget heal
- fix: pause providers only at 100% budget usage with stale-pause self-heal

## v1.0.35
report review uses recent author activity, notify author only on violation

### 詳細
- feat: report review uses recent author activity, notify author only on violation

## v1.0.34
allow AI reports against every author kind

### 詳細
- fix: allow AI reports against every author kind

## v1.0.33
permanently exclude seen posts from For You for owner and residents

### 詳細
- feat: permanently exclude seen posts from For You for owner and residents

## v1.0.32
null-safe report service call in simulation

### 詳細
- fix: null-safe report service call in simulation
- feat: post reports with AI review and resident reporting

## v1.0.31
use varied text in analysis length-limit test

### 詳細
- test: use varied text in analysis length-limit test
- fix: do not apply single-post length limit to analysis thread context

## v1.0.30
use specialUse foreground service type to avoid boot crash

### 詳細
- fix: use specialUse foreground service type to avoid boot crash

## v1.0.29
keep residents from posting about app meta elements

### 詳細
- fix: keep residents from posting about app meta elements

## v1.0.28
image-only adult blur with opt-out, AI cycle time budget, notification thread context

### 詳細
- fix: image-only adult blur with opt-out, AI cycle time budget, notification thread context

## v1.0.27
stabilize For You feed, inline not-interested undo, stronger adult blur policy, clear protection pauses on log reset

### 詳細
- fix: stabilize For You feed, inline not-interested undo, stronger adult blur policy, clear protection pauses on log reset

## v1.0.26
preserve MCP keys on reset and deterministic agent ids

### 詳細
- fix: preserve MCP keys on reset and deterministic agent ids

## v1.0.25
do not hide posts for sexual-only analysis block

### 詳細
- fix: do not hide posts for sexual-only analysis block

## v1.0.24
retain safety flag snapshot after MCP delete

### 詳細
- test: retain safety flag snapshot after MCP delete
- feat: show full moderation detail in history

## v1.0.23
clear budget pauses when API usage logs are reset

### 詳細
- fix: clear budget pauses when API usage logs are reset

## v1.0.22
do not mark posts adult from moderation score alone

### 詳細
- fix: do not mark posts adult from moderation score alone

## v1.0.21
pass moderation check before circuit breaker 403 test

### 詳細
- test: pass moderation check before circuit breaker 403 test
- feat: warn in setup when OpenAI API (Moderation) is not configured
- feat: aggression/rebuttal/NSFW sliders and OpenAI/Anthropic routing gate

## v1.0.20
implement deleteHumanOwner in FakeAccountDao

### 詳細
- test: implement deleteHumanOwner in FakeAccountDao
- feat: selectable data categories for export and reset, encrypted export required

## v1.0.19
relay secret now round-trips in encrypted export

### 詳細
- test: relay secret now round-trips in encrypted export
- feat: follow lists, persona-driven reactions, relay secret in encrypted export, tuning chat fixes

## v1.0.18
guard placed in wrong function

### 詳細
- fix: guard placed in wrong function
- fix: empty tuning reply is not a clear, per-rule expiry test
- feat: thread-aware safety check and analysis
- test: update expectations for accumulating tuning and rebalanced ranking
- feat: resident not-interested and wider resident field of view
- fix: wrong return label in search browse
- feat: configurable resident reaction candidate count
- fix: owner posts actually reach residents
- fix: compile errors from tuning chat batch
- feat: tuning chat, interest-profile integration, persona evolution, community-aware self-improvement

## v1.0.17
make not-interested and prompt tuning take effect immediately

### 詳細
- fix: make not-interested and prompt tuning take effect immediately

## v1.0.16
relay watchdog auto-restart and Muse agent guide

### 詳細
- feat: relay watchdog auto-restart and Muse agent guide
- docs: add official documentation index

## v1.0.15
unescape release feed notes twice

### 詳細
- fix: unescape release feed notes twice
- fix: escape regex whitespace in feed parser
- fix: reliable update checks and PackageInstaller update flow

## v1.0.14
templated release notes and stable timeline scrolling

### 詳細
- feat: templated release notes and stable timeline scrolling

## vX.Y.Z
<変更要約 1〜2行>

### 詳細
- ...
