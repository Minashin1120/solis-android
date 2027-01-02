package com.solis.sns.data.llm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.ApiUsageDao
import com.solis.sns.data.local.dao.LlmConfigDao
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class BudgetReservation(
    val id: String,
    val providerId: String,
    val providerType: String = "",
    val providerName: String = "",
    val estimatedTokens: Long,
    val estimatedCostUsd: Double,
    val createdAtMs: Long,
    val purposeKey: String? = null,
)

sealed class ReservationResult {
    data class Approved(val reservation: BudgetReservation) : ReservationResult()
    data class Rejected(
        val reason: String,
        val providerPausedUntilMs: Long? = null,
        val isProviderScoped: Boolean = false,
    ) : ReservationResult()
}

/**
 * Concurrency-safe, reservation-based budget and daily quota guard.
 * Guarantees that concurrent background/foreground LLM or Image calls never exceed a
 * provider's configured tokenLimit or costLimitUsd. A call whose estimate would cross
 * a limit is rejected without pausing the provider; the provider pauses for
 * `budgetPauseDurationMinutes` only once settled usage actually reaches a limit.
 */
class ApiQuotaManager(
    private val llmConfigDao: LlmConfigDao,
    private val apiUsageDao: ApiUsageDao,
    private val clock: Clock,
    private val reservationTtlMs: Long = 180_000L,
) {
    private val mutex = Mutex()
    private val activeReservations = mutableMapOf<String, BudgetReservation>()

    suspend fun reserveBudget(
        provider: LlmProviderEntity,
        estimate: TokenCostEstimate,
        dailyGlobalCallLimit: Int,
        humanReservePercent: Int,
        isHumanTriggered: Boolean,
        purposeKey: String? = null,
        purposeDailyLimit: Int? = null,
        excludePurpose: String? = null,
    ): ReservationResult = mutex.withLock {
        val now = clock.nowMs()
        evictExpiredReservationsLocked(now)

        // Dedicated per-purpose budget (e.g. settings assistant separated from SNS generation).
        // A purpose-keyed call is governed ONLY by its own FINITE limit and never by the global cap.
        // A missing or non-positive (0) limit is rejected rather than treated as unlimited.
        if (purposeKey != null) {
            val limit = purposeDailyLimit
            if (limit == null || limit <= 0) {
                return ReservationResult.Rejected(
                    "専用予算の日次API上限が未設定または0以下のため実行できません。1以上の上限を設定してください",
                )
            }
            val todayCalls = apiUsageDao.countCallsForDateByPurpose(clock.todayDateKey(), purposeKey) +
                activeReservations.values.count { it.purposeKey == purposeKey }
            if (todayCalls >= limit) {
                return ReservationResult.Rejected(
                    "設定アシスタント専用の日次API上限 ($limit 回) に達しました",
                )
            }
        } else if (dailyGlobalCallLimit > 0) {
            // Check global daily call cap + human-priority reserve
            val activeCount = if (excludePurpose != null) {
                activeReservations.values.count { it.purposeKey != excludePurpose }
            } else {
                activeReservations.size
            }
            val todayCalls = if (excludePurpose != null) {
                apiUsageDao.countCallsForDateExcludingPurpose(clock.todayDateKey(), excludePurpose)
            } else {
                apiUsageDao.countCallsForDate(clock.todayDateKey())
            } + activeCount
            val effectiveLimit = if (isHumanTriggered) {
                dailyGlobalCallLimit
            } else {
                val reservedForHuman = (dailyGlobalCallLimit * humanReservePercent) / 100
                (dailyGlobalCallLimit - reservedForHuman).coerceAtLeast(1)
            }
            if (todayCalls >= effectiveLimit) {
                return ReservationResult.Rejected(
                    if (isHumanTriggered) {
                        "1日の全体APIコール上限 ($dailyGlobalCallLimit 回) に達しました"
                    } else {
                        "自律AI用の日次API上限 ($effectiveLimit 回・人間優先枠確保) に達しました"
                    },
                )
            }
        }

        // Reload fresh provider state inside lock
        var freshProvider = llmConfigDao.getProviderById(provider.id) ?: provider
        if (!freshProvider.isEnabled || !freshProvider.circuitBrokenReason.isNullOrBlank()) {
            return ReservationResult.Rejected(
                reason = "プロバイダー ${freshProvider.displayName} は停止中です",
                isProviderScoped = true,
            )
        }

        var usedTokens = apiUsageDao.sumTokensForProviderSince(
            freshProvider.id,
            freshProvider.budgetWindowStartEpochMs,
        )
        var usedCost = apiUsageDao.sumCostForProviderSince(
            freshProvider.id,
            freshProvider.budgetWindowStartEpochMs,
        )

        // A budget pause is only valid once settled usage has actually reached
        // a limit. Older builds also paused when a single call's estimate would
        // cross the limit (e.g. stopping at 84% or 99% used); clear such a
        // stale pause instead of keeping the provider locked below 100%.
        val pausedUntil = freshProvider.budgetPausedUntilEpochMs
        if (pausedUntil != null) {
            if (!isPauseExpired(pausedUntil, now)) {
                if (hasReachedLimit(freshProvider, usedTokens, usedCost)) {
                    return ReservationResult.Rejected(
                        reason = "予算上限により自動停止中です",
                        providerPausedUntilMs = pausedUntil,
                        isProviderScoped = true,
                    )
                }
                llmConfigDao.setProviderBudgetPause(freshProvider.id, null)
                freshProvider = freshProvider.copy(budgetPausedUntilEpochMs = null)
            } else {
                llmConfigDao.resetProviderBudgetWindow(freshProvider.id, now)
                freshProvider = freshProvider.copy(
                    budgetPausedUntilEpochMs = null,
                    budgetWindowStartEpochMs = now,
                )
                usedTokens = 0L
                usedCost = 0.0
            }
        }

        // Settled usage at/over a limit (e.g. the limit was lowered after the
        // usage was recorded) pauses the provider from here.
        if (hasReachedLimit(freshProvider, usedTokens, usedCost)) {
            val pauseUntil = now + freshProvider.budgetPauseDurationMinutes.coerceAtLeast(1) * 60_000L
            llmConfigDao.setProviderBudgetPause(freshProvider.id, pauseUntil)
            return ReservationResult.Rejected(
                reason = "予算上限に達したため ${freshProvider.budgetPauseDurationMinutes} 分間停止します",
                providerPausedUntilMs = pauseUntil,
                isProviderScoped = true,
            )
        }

        val inFlightForProvider = activeReservations.values.filter { it.providerId == freshProvider.id }
        val reservedTokens = inFlightForProvider.sumOf { it.estimatedTokens }
        val reservedCost = inFlightForProvider.sumOf { it.estimatedCostUsd }

        // An estimate that would cross a limit rejects only this call. The
        // provider is not paused while settled usage is still below 100%, so
        // a smaller call can still go through.
        val tokenLimit = freshProvider.tokenLimit
        if (tokenLimit != null && tokenLimit > 0L) {
            if (usedTokens + reservedTokens + estimate.estimatedTotalTokens > tokenLimit) {
                return ReservationResult.Rejected(
                    reason = "トークン上限 ($tokenLimit) の残り枠に今回の推定使用量が収まりません",
                    isProviderScoped = true,
                )
            }
        }

        val costLimit = freshProvider.costLimitUsd
        if (costLimit != null && costLimit > 0.0) {
            if (usedCost + reservedCost + estimate.estimatedCostUsd > costLimit) {
                return ReservationResult.Rejected(
                    reason = "予算上限 ($${"%.4f".format(costLimit)}) の残り枠に今回の推定費用が収まりません",
                    isProviderScoped = true,
                )
            }
        }

        val reservation = BudgetReservation(
            id = UUID.randomUUID().toString(),
            providerId = freshProvider.id,
            providerType = freshProvider.providerType,
            providerName = freshProvider.displayName,
            estimatedTokens = estimate.estimatedTotalTokens,
            estimatedCostUsd = estimate.estimatedCostUsd,
            createdAtMs = now,
            purposeKey = purposeKey,
        )
        activeReservations[reservation.id] = reservation
        ReservationResult.Approved(reservation)
    }

    suspend fun settleReservation(
        reservation: BudgetReservation,
        model: LlmModelConfigEntity,
        purpose: String,
        usage: LlmUsage,
        latencyMs: Long,
        success: Boolean,
        safetyBlocked: Boolean = false,
        // v13 refusal/403 detail for the on-device moderation history.
        httpStatus: Int? = null,
        failureKind: String? = null,
        refusalReason: String? = null,
        circuitBreakerReason: String? = null,
        contentSnapshot: String? = null,
        contentImageCount: Int? = null,
        contentMetadata: String? = null,
    ) = mutex.withLock {
        val now = clock.nowMs()
        activeReservations.remove(reservation.id)

        val actualCostUsd = usage.exactCostUsd
            ?: if (model.pricePerImageUsd > 0.0 && usage.totalTokens == 0L) {
                if (success) model.pricePerImageUsd else 0.0
            } else {
                TokenEstimator.calculateTokenCostUsd(model, usage.promptTokens, usage.completionTokens)
            }

        apiUsageDao.insert(
            ApiUsageLogEntity(
                id = UUID.randomUUID().toString(),
                dateKey = clock.todayDateKey(),
                providerId = reservation.providerId,
                modelId = model.modelId,
                purpose = purpose,
                promptTokens = usage.promptTokens,
                completionTokens = usage.completionTokens,
                estimatedPromptTokens = reservation.estimatedTokens,
                costUsd = actualCostUsd,
                success = success,
                safetyBlocked = safetyBlocked,
                latencyMs = latencyMs,
                createdAt = now,
                cachedPromptTokens = usage.cachedPromptTokens,
                cacheWritePromptTokens = usage.cacheWritePromptTokens,
                reasoningTokens = usage.reasoningTokens,
                providerType = reservation.providerType,
                providerName = reservation.providerName,
                httpStatus = httpStatus,
                failureKind = failureKind,
                refusalReason = refusalReason,
                circuitBreakerReason = circuitBreakerReason,
                contentSnapshot = contentSnapshot,
                contentImageCount = contentImageCount,
                contentMetadata = contentMetadata,
            ),
        )

        // Post-settlement actual-usage threshold check
        val provider = llmConfigDao.getProviderById(reservation.providerId) ?: return@withLock
        val windowStart = provider.budgetWindowStartEpochMs
        val usedTokens = apiUsageDao.sumTokensForProviderSince(provider.id, windowStart)
        val usedCost = apiUsageDao.sumCostForProviderSince(provider.id, windowStart)
        val alreadyPaused = provider.budgetPausedUntilEpochMs?.let { !isPauseExpired(it, now) } == true
        if (!alreadyPaused && hasReachedLimit(provider, usedTokens, usedCost)) {
            val pauseUntil = now + provider.budgetPauseDurationMinutes.coerceAtLeast(1) * 60_000L
            llmConfigDao.setProviderBudgetPause(provider.id, pauseUntil)
        }
    }

    suspend fun releaseReservation(reservation: BudgetReservation) = mutex.withLock {
        activeReservations.remove(reservation.id)
    }

    suspend fun getProviderUsageSummary(provider: LlmProviderEntity): ProviderUsageSummary = mutex.withLock {
        val now = clock.nowMs()
        evictExpiredReservationsLocked(now)
        if (isPauseExpired(provider.budgetPausedUntilEpochMs, now)) {
            return@withLock ProviderUsageSummary(
                usedTokens = 0L,
                usedCostUsd = 0.0,
                pausedUntilEpochMs = null,
            )
        }
        val windowStart = provider.budgetWindowStartEpochMs
        val usedTokens = apiUsageDao.sumTokensForProviderSince(provider.id, windowStart)
        val usedCost = apiUsageDao.sumCostForProviderSince(provider.id, windowStart)
        val pausedUntil = effectivePausedUntil(provider, usedTokens, usedCost, now)
        ProviderUsageSummary(
            usedTokens = usedTokens,
            usedCostUsd = usedCost,
            pausedUntilEpochMs = pausedUntil,
        )
    }

    /**
     * Self-heal stale budget pauses: a provider paused while its settled
     * usage is still below every configured limit (older builds paused when
     * an estimate would cross the limit) is unlocked immediately. Expired
     * pauses reset the budget window, matching [reserveBudget]. Returns how
     * many providers were unlocked or resumed. Called on app startup, by
     * BudgetPauseHealWorker, before routing, and when budget screens open.
     */
    suspend fun healStaleBudgetPauses(): Int = mutex.withLock {
        val now = clock.nowMs()
        var healed = 0
        for (provider in llmConfigDao.getAllProviders()) {
            val pausedUntil = provider.budgetPausedUntilEpochMs ?: continue
            if (isPauseExpired(pausedUntil, now)) {
                llmConfigDao.resetProviderBudgetWindow(provider.id, now)
                healed++
                continue
            }
            val usedTokens = apiUsageDao.sumTokensForProviderSince(
                provider.id,
                provider.budgetWindowStartEpochMs,
            )
            val usedCost = apiUsageDao.sumCostForProviderSince(
                provider.id,
                provider.budgetWindowStartEpochMs,
            )
            if (!hasReachedLimit(provider, usedTokens, usedCost)) {
                llmConfigDao.setProviderBudgetPause(provider.id, null)
                healed++
            }
        }
        healed
    }

    suspend fun activeReservationCount(): Int = mutex.withLock {
        evictExpiredReservationsLocked(clock.nowMs())
        activeReservations.size
    }

    private fun evictExpiredReservationsLocked(nowMs: Long) {
        val expired = activeReservations.values
            .filter { nowMs - it.createdAtMs > reservationTtlMs }
            .map { it.id }
        expired.forEach { activeReservations.remove(it) }
    }

    companion object {
        fun isPauseExpired(pausedUntilEpochMs: Long?, nowEpochMs: Long): Boolean =
            pausedUntilEpochMs != null && nowEpochMs >= pausedUntilEpochMs

        fun hasReachedLimit(
            provider: LlmProviderEntity,
            usedTokens: Long,
            usedCostUsd: Double,
        ): Boolean {
            val hitTokenLimit = provider.tokenLimit?.let { it > 0L && usedTokens >= it } == true
            val hitCostLimit = provider.costLimitUsd?.let { it > 0.0 && usedCostUsd >= it } == true
            return hitTokenLimit || hitCostLimit
        }

        fun effectivePausedUntil(
            provider: LlmProviderEntity,
            usedTokens: Long,
            usedCostUsd: Double,
            nowEpochMs: Long,
        ): Long? = provider.budgetPausedUntilEpochMs?.takeIf {
            !isPauseExpired(it, nowEpochMs) && hasReachedLimit(provider, usedTokens, usedCostUsd)
        }
    }
}

data class ProviderUsageSummary(
    val usedTokens: Long,
    val usedCostUsd: Double,
    val pausedUntilEpochMs: Long?,
)
