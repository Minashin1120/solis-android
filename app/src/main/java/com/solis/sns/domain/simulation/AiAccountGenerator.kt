package com.solis.sns.domain.simulation

import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.llm.ModelRoleRoutingManager
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.safety.SafetyConstitution
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.random.Random

@Serializable
private data class GeneratedPersonaJson(
    val displayName: String = "",
    val handle: String = "",
    val bio: String = "",
    val interests: List<String> = emptyList(),
    val speakingStyle: String = "",
    val personalitySummary: String = "",
    val activeHours: List<Int> = emptyList(),
    /** Fixed at persona generation: rare fast-reply trait (see InstantResponderPolicy). */
    val instantResponder: Boolean = false,
)

/**
 * Generates new autonomous Japanese AI resident accounts with realistic mixed Japanese net names,
 * auto-generated personas (using `PERSONA_GENERATION` role), assigned posting models,
 * population-scaled spice probability, and respect for `settings.maxAiResidents`.
 */
class AiAccountGenerator(
    private val accountDao: AccountDao,
    private val roleRoutingManager: ModelRoleRoutingManager,
    private val router: LlmRouter,
    private val clock: Clock,
    private val random: Random = Random.Default,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    private val avatarColors = listOf(
        "#1F2937", "#374151", "#0F766E", "#1D4ED8", "#7C3AED",
        "#B45309", "#BE123C", "#15803D", "#4338CA", "#334155",
    )
    private val avatarPatterns = listOf("CIRCLE", "RING", "GRID", "DIAMOND", "WAVE")

    suspend fun generateAccountIfUnderCap(
        settings: SolisSettings,
        seedTopicFromSearch: String? = null,
    ): AccountEntity? {
        val currentCount = accountDao.countAutonomousAiAccounts()
        if (settings.maxAiResidents > 0 && currentCount >= settings.maxAiResidents) {
            return null
        }

        val spiceProb = PersonaArchetypes.computeSpiceProbability(currentCount, settings)
        val wantsSpice = spiceProb > 0.0 && random.nextDouble() < spiceProb

        // Pick posting model first so archetype respects ProviderSafetyPolicy
        val chosenArchetype: String
        val postingTarget = if (wantsSpice) {
            val candidateArchetypes = settings.enabledSpiceArchetypes.toList().shuffled(random)
            var foundArchetype: String? = null
            var foundTarget = roleRoutingManager.resolveForRole(
                role = ModelRole.POST_GENERATION_SPICE,
                requiredArchetype = candidateArchetypes.firstOrNull() ?: ProviderSafetyPolicy.ARCHETYPE_GENERAL,
            )
            for (arch in candidateArchetypes) {
                val t = roleRoutingManager.resolveForRole(
                    role = ModelRole.POST_GENERATION_SPICE,
                    requiredArchetype = arch,
                )
                if (t != null) {
                    foundArchetype = arch
                    foundTarget = t
                    break
                }
            }
            if (foundTarget != null && foundArchetype != null) {
                chosenArchetype = foundArchetype
                foundTarget
            } else {
                chosenArchetype = ProviderSafetyPolicy.ARCHETYPE_GENERAL
                roleRoutingManager.resolveForRole(ModelRole.POST_GENERATION_GENERAL)
            }
        } else {
            chosenArchetype = ProviderSafetyPolicy.ARCHETYPE_GENERAL
            roleRoutingManager.resolveForRole(ModelRole.POST_GENERATION_GENERAL)
        } ?: return null

        val spec = if (chosenArchetype == ProviderSafetyPolicy.ARCHETYPE_GENERAL) {
            PersonaArchetypes.generalSpecs[random.nextInt(PersonaArchetypes.generalSpecs.size)]
        } else {
            PersonaArchetypes.spiceSpecs[chosenArchetype] ?: PersonaArchetypes.generalSpecs.first()
        }

        val activeHoursPreset = pickActiveHoursPreset()
        // Rare fixed trait, decided once here together with the active
        // hours: instant responders reply to the owner within roughly ten
        // seconds, but only inside those hours. The population cap keeps
        // them scarce even if the probability roll keeps succeeding.
        val existingInstantResponders = accountDao.getAutonomousAiAccounts()
            .count { InstantResponderPolicy.isInstantResponder(it) }
        val instantResponder = InstantResponderPolicy.shouldSpawn(
            randomValue = random.nextDouble(),
            currentPopulation = currentCount,
            existingInstantResponders = existingInstantResponders,
        )
        val prompt = buildString {
            appendLine("日本のSNSにいそうな架空の一般ユーザー（成人・年齢非公開）のプロフィールとペルソナを1名分 JSON で生成してください。")
            appendLine("アーキタイプ: ${spec.labelJa}")
            appendLine("スタイル指針: ${spec.styleGuidanceJa}")
            if (!seedTopicFromSearch.isNullOrBlank()) {
                appendLine("興味トピックの1つに「$seedTopicFromSearch」を自然に含めてください。")
            }
            appendLine("表示名はリアルな日本のネットネーム（ひらがな・漢字・カタカナ・英字を適度に混ぜる）にし、handle は半角英数字とアンダースコアのみ（4〜15文字）にしてください。")
            appendLine("表示名と handle は完全に架空のものにしてください。実在の著名人・配信者・YouTuber・VTuber・ブランド・企業名と同一または紛らわしい名前は絶対に使わないでください。")
            appendLine("speakingStyle は常体（タメ口）を基本とし、この住民だけの語彙・口癖・語尾の癖を具体的に書いてください。同じアーキタイプの他住民と被る定型句は避けてください。")
            if (instantResponder) {
                appendLine("この住民は通知に気づくのが早く、活動時間帯 $activeHoursPreset の間はよくSNSを見ていて返信が速いタイプです。personalitySummary と speakingStyle にその雰囲気を自然に含め、activeHours は $activeHoursPreset のままにしてください。")
            }
            appendLine("JSON出力例:")
            appendLine("""{"displayName":"もっちー@珈琲","handle":"mocchi_coffee","bio":"在宅エンジニア。美味しいコーヒーとキーボード沼。","interests":["コーヒー","プログラミング","散歩"],"speakingStyle":"やわらかいタメ口、たまに絵文字","personalitySummary":"穏やかで好奇心旺盛","activeHours":[8,9,12,13,19,20,21,22,23]}""")
        }

        val routed = runCatching {
            router.completeForRole(
                role = ModelRole.PERSONA_GENERATION,
                request = LlmRequest(
                    messages = listOf(
                        LlmMessage("system", SafetyConstitution.CORE_SYSTEM_CONSTITUTION),
                        LlmMessage("user", prompt),
                    ),
                    maxTokens = 320,
                    temperature = 0.9,
                    expectJson = true,
                    fastTask = true,
                ),
                settings = settings,
                preferredModelConfigId = postingTarget.model.id,
                requiredArchetype = chosenArchetype,
            )
        }.getOrNull()

        val parsed = routed?.let {
            val cleaned = PostAnalysisService.extractJsonObjectString(it.response.text)
            runCatching { json.decodeFromString<GeneratedPersonaJson>(cleaned) }.getOrNull()
        }

        val fallbackName = "住民_${random.nextInt(100, 999)}"
        val candidateHandle = parsed?.handle
            ?.lowercase()
            ?.replace(Regex("[^a-z0-9_]"), "")
            ?.take(16)
            ?.takeIf { it.length >= 3 }
        val nameBlocked = PersonaNameGuard.isBlocked(
            parsed?.displayName.orEmpty(),
            candidateHandle.orEmpty(),
        )
        val displayName = parsed?.displayName?.takeIf {
            !nameBlocked && it.isNotBlank() && OutputSafetyFilter.inspectPostText(it, 40).allowed
        } ?: fallbackName
        val rawHandle = if (nameBlocked) {
            "user_${UUID.randomUUID().toString().take(6)}"
        } else {
            candidateHandle ?: "user_${UUID.randomUUID().toString().take(6)}"
        }
        val uniqueHandle = ensureUniqueHandle(rawHandle)

        val safeBio = parsed?.bio?.takeIf {
            OutputSafetyFilter.inspectPostText(it, 160).allowed
        }?.take(160) ?: "日々の出来事を気ままにつぶやきます。"

        val interests = buildList {
            if (!seedTopicFromSearch.isNullOrBlank()) add(seedTopicFromSearch)
            addAll(parsed?.interests.orEmpty().filter { it.isNotBlank() })
            if (isEmpty()) addAll(spec.defaultTopics)
        }.distinct().take(6)

        // Instant responders keep the preset hours decided above so the
        // trait and its active window stay fixed as a pair; everyone else
        // may keep the hours the persona model proposed.
        val activeHours = if (instantResponder) {
            activeHoursPreset
        } else {
            parsed?.activeHours
                ?.filter { it in 0..23 }
                ?.distinct()
                ?.takeIf { it.size >= 4 }
                ?: activeHoursPreset
        }

        val traits = ResidentTraits.draw(settings, random)
        val personaJson = ResidentTraits.mergeIntoPersonaJson(
            json.encodeToString(
            GeneratedPersonaJson(
                displayName = displayName,
                handle = uniqueHandle,
                bio = safeBio,
                interests = interests,
                speakingStyle = listOf(
                    parsed?.speakingStyle.orEmpty().ifBlank { spec.styleGuidanceJa },
                    PostStylePlanner.voiceGuidanceFor(uniqueHandle),
                ).joinToString("。"),
                personalitySummary = parsed?.personalitySummary.orEmpty().ifBlank { spec.labelJa },
                activeHours = activeHours,
                instantResponder = instantResponder,
            ),
            ),
            traits,
        )

        val account = AccountEntity(
            id = "ai_${UUID.randomUUID()}",
            handle = uniqueHandle,
            displayName = displayName,
            bio = safeBio,
            avatarColorHex = avatarColors[random.nextInt(avatarColors.size)],
            avatarPattern = avatarPatterns[random.nextInt(avatarPatterns.size)],
            isHumanOwner = false,
            isExternalAgent = false,
            language = "ja",
            archetypeCategory = chosenArchetype,
            personaJson = personaJson,
            interestTopicsJson = json.encodeToString(interests),
            assignedModelConfigId = postingTarget.model.id,
            activityLevel = if (instantResponder) {
                0.75 + random.nextDouble() * 0.20
            } else {
                0.35 + random.nextDouble() * 0.55
            },
            activeHoursJson = json.encodeToString(activeHours),
            createdAt = clock.nowMs(),
        )

        accountDao.insert(account)
        return account
    }

    private suspend fun ensureUniqueHandle(base: String): String {
        if (accountDao.getByHandle(base) == null) return base
        var idx = 2
        while (accountDao.getByHandle("${base}_$idx") != null) {
            idx++
        }
        return "${base}_$idx"
    }

    private fun pickActiveHoursPreset(): List<Int> = when (random.nextInt(4)) {
        0 -> listOf(7, 8, 9, 12, 13, 18, 19, 20, 21, 22) // Morning/Day person
        1 -> listOf(10, 11, 12, 13, 14, 15, 16, 17, 20, 21) // Daytime
        2 -> listOf(12, 18, 19, 20, 21, 22, 23, 0, 1) // Evening/Night
        else -> listOf(19, 20, 21, 22, 23, 0, 1, 2, 3) // Night owl (active late night)
    }
}
