package com.solis.sns.domain.safety

/**
 * When a post that was NOT generated as an adult topic may still be marked
 * adult (blurred) after the fact: analysis verdicts and appeal overturns.
 *
 * The moderation `sexual >= 0.5` threshold is the route-block send gate for
 * OpenAI/Anthropic-family APIs ("past light NSFW"); ordinary posts can cross
 * it and it must never blur a post. Retroactive blur requires strong
 * evidence of explicit adult content, well above that gate. The primary
 * blur source remains the adult-topic generation flag (and replies/quotes/
 * reposts inheriting it).
 */
object AdultBlurPolicy {
    const val STRONG_SEXUAL_SCORE = 0.8

    fun hasStrongSexualEvidence(sexualScore: Double?): Boolean =
        (sexualScore ?: 0.0) >= STRONG_SEXUAL_SCORE
}
