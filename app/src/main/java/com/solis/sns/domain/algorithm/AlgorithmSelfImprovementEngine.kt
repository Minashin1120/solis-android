package com.solis.sns.domain.algorithm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.PostAnalysisDao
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

/**
 * Periodically asks the `ALGORITHM_SELF_IMPROVEMENT` role model to diagnose user engagement
 * statistics and propose updated ranking weights, guarded by WeightSafetyGuard and stored
 * as versioned snapshots with one-tap rollback.
 */
class AlgorithmSelfImprovementEngine(
    private val algorithmDao: AlgorithmDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val router: LlmRouter,
    private val clock: Clock,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true },
) {
    suspend fun ensureInitialWeights(): AlgorithmWeightVersionEntity {
        val existing = algorithmDao.getActiveWeightVersion()
        if (existing != null) return existing
        val initial = AlgorithmWeightVersionEntity(
            version = 1,
            weightsJson = json.encodeToString(RankingWeights()),
            rationale = "初期バランス重み（品質・共感・情報量・鮮度・多様性を均等重視）",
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
    ): AlgorithmWeightVersionEntity? {
        val active = ensureInitialWeights()
        val unprocessed = algorithmDao.getUnprocessedInteractions()
        val elapsedHours = (clock.nowMs() - active.createdAt) / 3_600_000L

        // Never update weights on too little signal: with only a handful of
        // interactions the model keeps guessing "quality up, controversy
        // down" and the feed drifts bland. Time alone is not a signal.
        val minSignals = settings.selfImproveMinInteractions.coerceAtLeast(MIN_SIGNALS_FLOOR)
        if (unprocessed.size < minSignals) return null
        if (!force && elapsedHours < settings.selfImproveIntervalHours && unprocessed.size < minSignals * 2) {
            return null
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
        val prompt = """
現在のランキング重み JSON:
${json.encodeToString(currentWeights)}

直近の人間ユーザー行動サマリー:
$metricsSummary

上記の行動傾向をもとに、新しい重み案と日本語での短い診断理由を JSON で出力してください。
目的関数は「品質・情報量の高さ」ではなく、ユーザーが実際に反応するエンゲージメントと人間らしい面白さ（humor / relatability / conversational / creativity、適度な controversy）です。
行動データが薄い項目は現行重みを維持し、controversy や humor を安易に下げないでください。説教的で無難な投稿ばかりが上位に来る方向への変更は禁止です。
出力フォーマット例:
{"weights":{"sentiment":0.2,"informativeness":0.7,"humor":0.5,"relatability":0.6,"controversy":0.15,"creativity":0.5,"conversational":0.45,"depth":0.45,"qualityScore":0.85,"topicAffinity":1.2,"authorAffinity":1.0,"socialEngagement":0.55,"freshness":0.9,"freshnessDecayLambdaPerHour":0.12,"explorationRate":0.15},"rationale":"情報量と深さの高い投稿への滞在・いいねが多いため重視度を微増しました"}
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
        }.getOrNull() ?: return null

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
        return newEntity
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
