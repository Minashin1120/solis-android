package com.solis.sns.domain.algorithm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.SafetyConstitution
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class WeightProposalResponse(
    val weights: RankingWeights = RankingWeights(),
    val rationale: String = "行動ログに基づく重み微調整",
)

sealed class SelfImprovementResult {
    data class Applied(
        val version: Int,
        val rationale: String,
        val signalCount: Int,
        val weightChanges: List<String>,
    ) : SelfImprovementResult()

    /** Conditions not met; nothing was changed and no model call was made. */
    data class Skipped(val reason: String) : SelfImprovementResult()

    /** The model call failed (no model configured, budget, provider error). */
    data class Failed(val reason: String) : SelfImprovementResult()
}

/**
 * Periodically asks the `ALGORITHM_SELF_IMPROVEMENT` role model to diagnose user engagement
 * statistics and propose updated ranking weights, guarded by WeightSafetyGuard and stored
 * as versioned snapshots with one-tap rollback.
 */
class AlgorithmSelfImprovementEngine(
    private val algorithmDao: AlgorithmDao,
    private val postAnalysisDao: PostAnalysisDao,
    /** For community-wide (resident reaction) statistics; optional in tests. */
    private val postDao: PostDao? = null,
    private val router: LlmRouter,
    private val clock: Clock,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true },
) {
    suspend fun ensureInitialWeights(): AlgorithmWeightVersionEntity {
        val existing = algorithmDao.getActiveWeightVersion()
        if (existing != null) {
            // One-time rebalance: installs still on the old bland-leaning
            // defaults (quality/informativeness heavy, controversy and
            // exploration tiny) move to the rebalanced defaults as a new
            // generation. Customized/optimized weights are left alone.
            val current = runCatching {
                json.decodeFromString<RankingWeights>(existing.weightsJson)
            }.getOrNull()
            if (current != null && current == LEGACY_DEFAULT_WEIGHTS) {
                val nextVersion = (algorithmDao.getAllWeightVersions()
                    .maxOfOrNull { it.version } ?: existing.version) + 1
                val rebalanced = AlgorithmWeightVersionEntity(
                    version = nextVersion,
                    weightsJson = json.encodeToString(RankingWeights()),
                    rationale = "初期重みの再調整（ユーモア・議論性・創作性・探索を強化、品質・情報量を抑制）",
                    metricsSnapshotJson = "{}",
                    isActive = true,
                    createdAt = clock.nowMs(),
                )
                algorithmDao.upsertWeightVersion(rebalanced)
                algorithmDao.activateWeightVersion(nextVersion)
                return rebalanced
            }
            return existing
        }
        val initial = AlgorithmWeightVersionEntity(
            version = 1,
            weightsJson = json.encodeToString(RankingWeights()),
            rationale = "初期バランス重み（ユーモア・議論性・創作性・探索を重視）",
            metricsSnapshotJson = "{}",
            isActive = true,
            createdAt = clock.nowMs(),
        )
        algorithmDao.upsertWeightVersion(initial)
        return initial
    }

    suspend fun getActiveWeights(): RankingWeights {
        val active = ensureInitialWeights()
        return runCatching { json.decodeFromString<RankingWeights>(active.weightsJson) }
            .getOrDefault(RankingWeights())
    }

    suspend fun maybeOptimize(
        settings: SolisSettings,
        force: Boolean = false,
    ): AlgorithmWeightVersionEntity? =
        when (val result = optimizeWithReport(settings, force)) {
            is SelfImprovementResult.Applied ->
                algorithmDao.getAllWeightVersions().firstOrNull { it.version == result.version }
            else -> null
        }

    /**
     * Runs one self-improvement cycle and reports exactly what happened.
     * [force] (manual / settings-assistant execution) bypasses only the
     * interval gate; the minimum-signal gate always applies, so a forced run
     * on too little data is [SelfImprovementResult.Skipped] with the reason
     * instead of silently lowering the threshold.
     */
    suspend fun optimizeWithReport(
        settings: SolisSettings,
        force: Boolean = false,
    ): SelfImprovementResult {
        val active = ensureInitialWeights()
        val unprocessed = algorithmDao.getUnprocessedInteractions()
        val elapsedHours = (clock.nowMs() - active.createdAt) / 3_600_000L

        // Never update weights on too little signal: with only a handful of
        // interactions the model keeps guessing "quality up, controversy
        // down" and the feed drifts bland. Time alone is not a signal.
        val minSignals = settings.selfImproveMinInteractions.coerceAtLeast(MIN_SIGNALS_FLOOR)
        if (unprocessed.size < minSignals) {
            return SelfImprovementResult.Skipped(
                "未処理の行動ログが${unprocessed.size}件で、最小行動数${minSignals}件" +
                    "（下限${MIN_SIGNALS_FLOOR}件）に達していないため見送りました。" +
                    "設定は変更していません。いいね・滞在などの行動がたまると実行できます",
            )
        }
        if (!force && elapsedHours < settings.selfImproveIntervalHours && unprocessed.size < minSignals * 2) {
            return SelfImprovementResult.Skipped(
                "前回の自己改善から${elapsedHours}時間で、実行間隔${settings.selfImproveIntervalHours}時間に" +
                    "達していないため見送りました",
            )
        }

        val currentWeights = runCatching { json.decodeFromString<RankingWeights>(active.weightsJson) }
            .getOrDefault(RankingWeights())

        val analyses = postAnalysisDao.getAll().associateBy { it.postId }
        val positive = unprocessed.filter { it.rewardValue > 0.0 }
        val negative = unprocessed.filter { it.rewardValue < 0.0 }

        fun summarize(events: List<com.solis.sns.data.local.entity.UserInteractionEntity>): String {
            val matched = events.mapNotNull { analyses[it.postId] }
            if (matched.isEmpty()) return "データなし (${events.size}件)"
            return "件数=${matched.size}, humor=${"%.2f".format(matched.map { it.humor }.average())}, " +
                "info=${"%.2f".format(matched.map { it.informativeness }.average())}, " +
                "relatable=${"%.2f".format(matched.map { it.relatability }.average())}, " +
                "controversy=${"%.2f".format(matched.map { it.controversy }.average())}, " +
                "creativity=${"%.2f".format(matched.map { it.creativity }.average())}, " +
                "depth=${"%.2f".format(matched.map { it.depth }.average())}, " +
                "quality=${"%.2f".format(matched.map { it.qualityScore }.average())}"
        }

        val metricsSummary = "高評価: ${summarize(positive)} / 低評価: ${summarize(negative)}"

        // Community-wide view: what residents actually reacted to, not
        // only the owner. High-engagement posts vs ignored posts, by
        // analysis features. Owner behavior stays the primary signal;
        // resident reactions are secondary context so weights do not
        // drift away from the owner toward resident taste alone.
        val residentSummary = run {
            val dao = postDao ?: return@run "データなし"
            val recent = dao.getRecentVisible(limit = 300)
                .filter { it.replyToPostId == null && it.repostOfPostId == null }
            fun engagementOf(post: com.solis.sns.data.local.entity.PostEntity): Double =
                post.likeCount + 2.0 * post.replyCount +
                    2.5 * post.repostCount + 2.0 * post.quoteCount
            val engaged = recent.filter { engagementOf(it) > 0.0 }
                .sortedByDescending { engagementOf(it) }
            val ignored = recent.filter { engagementOf(it) == 0.0 }
            if (engaged.isEmpty()) return@run "データなし"
            val topEngaged = engaged.take((engaged.size / 4).coerceAtLeast(1))
            fun featureAverages(posts: List<com.solis.sns.data.local.entity.PostEntity>): String {
                val matched = posts.mapNotNull { analyses[it.id] }
                if (matched.isEmpty()) return "データなし (${posts.size}件)"
                return "件数=${matched.size}, humor=${"%.2f".format(matched.map { it.humor }.average())}, " +
                    "info=${"%.2f".format(matched.map { it.informativeness }.average())}, " +
                    "relatable=${"%.2f".format(matched.map { it.relatability }.average())}, " +
                    "controversy=${"%.2f".format(matched.map { it.controversy }.average())}, " +
                    "creativity=${"%.2f".format(matched.map { it.creativity }.average())}, " +
                    "depth=${"%.2f".format(matched.map { it.depth }.average())}, " +
                    "quality=${"%.2f".format(matched.map { it.qualityScore }.average())}"
            }
            "反応上位: ${featureAverages(topEngaged)} / 反応なし: ${featureAverages(ignored)}"
        }
        val prompt = """
${com.solis.sns.core.time.TimeContext.currentLine(clock.nowMs(), clock.zoneId())}
現在のランキング重み JSON:
${json.encodeToString(currentWeights)}

直近の人間ユーザー行動サマリー:
$metricsSummary

コミュニティ全体（AI住民の反応）サマリー:
$residentSummary

人間ユーザーの行動が主信号です。住民の反応は補助情報として扱い、住民の好みだけに寄せて人間ユーザーの反応傾向と矛盾する変更はしないでください。

上記の行動傾向をもとに、新しい重み案と日本語での短い診断理由を JSON で出力してください。
目的関数は「品質・情報量の高さ」ではなく、ユーザーが実際に反応するエンゲージメントと人間らしい面白さ（humor / relatability / conversational / creativity、適度な controversy）です。
行動データが薄い項目は現行重みを維持し、controversy や humor を安易に下げないでください。説教的で無難な投稿ばかりが上位に来る方向への変更は禁止です。
出力フォーマット例:
{"weights":{"sentiment":0.05,"informativeness":0.35,"humor":0.75,"relatability":0.45,"controversy":0.45,"creativity":0.7,"conversational":0.6,"depth":0.35,"qualityScore":0.35,"topicAffinity":1.2,"authorAffinity":1.0,"socialEngagement":0.55,"freshness":0.7,"freshnessDecayLambdaPerHour":0.06,"explorationRate":0.35},"rationale":"情報量と深さの高い投稿への滞在・いいねが多いため重視度を微増しました"}
""".trimIndent()

        val routed = runCatching {
            router.completeForRole(
                role = ModelRole.ALGORITHM_SELF_IMPROVEMENT,
                request = LlmRequest(
                    messages = listOf(
                        LlmMessage("system", SafetyConstitution.CORE_SYSTEM_CONSTITUTION),
                        LlmMessage("user", prompt),
                    ),
                    maxTokens = 450,
                    temperature = 0.2,
                    expectJson = true,
                    fastTask = false,
                ),
                settings = settings,
            )
        }.getOrElse { e ->
            return SelfImprovementResult.Failed(
                "自己改善モデルの呼び出しに失敗しました: ${e.message ?: e.javaClass.simpleName}",
            )
        }

        val cleaned = PostAnalysisService.extractJsonObjectString(routed.response.text)
        val proposal = runCatching { json.decodeFromString<WeightProposalResponse>(cleaned) }
            .getOrElse { WeightProposalResponse(currentWeights, "解析フォールバックのため現行重みを維持") }

        val guardedWeights = WeightSafetyGuard.guard(currentWeights, proposal.weights)
        val nextVersionNum = (algorithmDao.getAllWeightVersions().maxOfOrNull { it.version } ?: 1) + 1
        val newEntity = AlgorithmWeightVersionEntity(
            version = nextVersionNum,
            weightsJson = json.encodeToString(guardedWeights),
            rationale = "${proposal.rationale} (by ${routed.label})",
            metricsSnapshotJson = json.encodeToString(mapOf("summary" to metricsSummary)),
            isActive = true,
            createdAt = clock.nowMs(),
        )
        algorithmDao.upsertWeightVersion(newEntity)
        algorithmDao.activateWeightVersion(nextVersionNum)
        algorithmDao.markInteractionsProcessed(unprocessed.map { it.id })
        return SelfImprovementResult.Applied(
            version = nextVersionNum,
            rationale = newEntity.rationale,
            signalCount = unprocessed.size,
            weightChanges = weightChangeSummary(currentWeights, guardedWeights),
        )
    }

    /** Largest weight movements, formatted for chat / insight display. */
    fun weightChangeSummary(before: RankingWeights, after: RankingWeights): List<String> {
        val fields = listOf(
            "sentiment" to (before.sentiment to after.sentiment),
            "informativeness" to (before.informativeness to after.informativeness),
            "humor" to (before.humor to after.humor),
            "relatability" to (before.relatability to after.relatability),
            "controversy" to (before.controversy to after.controversy),
            "creativity" to (before.creativity to after.creativity),
            "conversational" to (before.conversational to after.conversational),
            "depth" to (before.depth to after.depth),
            "qualityScore" to (before.qualityScore to after.qualityScore),
            "topicAffinity" to (before.topicAffinity to after.topicAffinity),
            "authorAffinity" to (before.authorAffinity to after.authorAffinity),
            "socialEngagement" to (before.socialEngagement to after.socialEngagement),
            "freshness" to (before.freshness to after.freshness),
            "explorationRate" to (before.explorationRate to after.explorationRate),
        )
        return fields
            .filter { (_, pair) -> kotlin.math.abs(pair.second - pair.first) >= 0.005 }
            .sortedByDescending { (_, pair) -> kotlin.math.abs(pair.second - pair.first) }
            .take(6)
            .map { (name, pair) ->
                "$name: ${"%.2f".format(pair.first)} → ${"%.2f".format(pair.second)}"
            }
    }

    companion object {
        /** Hard floor: fewer unprocessed signals than this never moves weights. */
        const val MIN_SIGNALS_FLOOR = 20
    }

    suspend fun rollbackToVersion(version: Int): Boolean {
        val versions = algorithmDao.getAllWeightVersions()
        if (versions.none { it.version == version }) return false
        algorithmDao.activateWeightVersion(version)
        return true
    }
}


private val LEGACY_DEFAULT_WEIGHTS = RankingWeights(
    sentiment = 0.20,
    informativeness = 0.65,
    humor = 0.45,
    relatability = 0.60,
    controversy = 0.15,
    creativity = 0.50,
    conversational = 0.45,
    depth = 0.40,
    qualityScore = 0.80,
    topicAffinity = 1.20,
    authorAffinity = 1.00,
    socialEngagement = 0.55,
    freshness = 0.90,
    freshnessDecayLambdaPerHour = 0.12,
    explorationRate = 0.15,
)
