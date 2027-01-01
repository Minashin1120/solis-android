package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.prefs.SolisSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * Per-resident numeric traits stored inside personaJson (no schema change,
 * no per-resident editing UI). Drawn uniformly at persona generation;
 * existing residents get a one-time uniform draw when first seen without
 * traits. Persona evolution / events nudge them gradually (see
 * [evolve]).
 */
data class ResidentTraits(
    /** 0..1 cap on how aggressive this resident may get. */
    val aggressionCap: Double,
    /** 0..1 tendency to engage posts they disagree with. */
    val rebuttalTendency: Double,
    /** 0..1 interest in adult topics. */
    val adultInterest: Double,
) {
    fun toJsonFields(): Map<String, Double> = mapOf(
        KEY_AGGRESSION_CAP to aggressionCap,
        KEY_REBUTTAL to rebuttalTendency,
        KEY_ADULT_INTEREST to adultInterest,
    )

    companion object {
        const val KEY_AGGRESSION_CAP = "aggressionCap"
        const val KEY_REBUTTAL = "rebuttalTendency"
        const val KEY_ADULT_INTEREST = "adultInterest"

        private val json = Json { ignoreUnknownKeys = true }

        /** Uniform draw honouring the generation-time distribution settings. */
        fun draw(settings: SolisSettings, random: Random): ResidentTraits {
            val abusive = random.nextInt(100) < settings.abusiveResidentPercent.coerceIn(0, 100)
            // Level 0 (calm) caps at 0.25, level 3 (quite rough abuse) at 1.0.
            val levelCap = (settings.maxAggressionLevel.coerceIn(0, 3) + 1) / 4.0
            val cap = if (abusive) {
                // Upper band up to the configured maximum level.
                (0.65 + 0.35 * random.nextDouble()) * levelCap
            } else {
                random.nextDouble() * 0.65 * levelCap
            }
            return ResidentTraits(
                aggressionCap = cap.coerceIn(0.0, 1.0),
                rebuttalTendency = random.nextDouble(),
                adultInterest = random.nextDouble(),
            )
        }

        fun fromAccount(account: AccountEntity): ResidentTraits? {
            val obj = runCatching { json.parseToJsonElement(account.personaJson).jsonObject }
                .getOrNull() ?: return null
            fun num(key: String): Double? = obj[key]?.jsonPrimitive?.doubleOrNull
            val cap = num(KEY_AGGRESSION_CAP) ?: return null
            return ResidentTraits(
                aggressionCap = cap.coerceIn(0.0, 1.0),
                rebuttalTendency = (num(KEY_REBUTTAL) ?: 0.5).coerceIn(0.0, 1.0),
                adultInterest = (num(KEY_ADULT_INTEREST) ?: 0.0).coerceIn(0.0, 1.0),
            )
        }

        /** Returns personaJson with trait fields merged in, preserving other keys. */
        fun mergeIntoPersonaJson(personaJson: String, traits: ResidentTraits): String {
            val existing = runCatching { json.parseToJsonElement(personaJson).jsonObject }
                .getOrDefault(JsonObject(emptyMap()))
            val merged = buildJsonObject {
                existing.forEach { (k, v) -> put(k, v) }
                traits.toJsonFields().forEach { (k, v) -> put(k, v) }
            }
            return merged.toString()
        }

        /**
         * Gradual drift from persona evolution / events in general.
         * [heat] is -1..1: heated events push caps up, calm ones down.
         */
        fun evolve(traits: ResidentTraits, heat: Double, random: Random): ResidentTraits {
            fun nudge(v: Double, scale: Double): Double =
                (v + heat.coerceIn(-1.0, 1.0) * scale + (random.nextDouble() - 0.5) * scale)
                    .coerceIn(0.0, 1.0)
            return ResidentTraits(
                aggressionCap = nudge(traits.aggressionCap, 0.05),
                rebuttalTendency = nudge(traits.rebuttalTendency, 0.04),
                adultInterest = nudge(traits.adultInterest, 0.03),
            )
        }
    }
}
