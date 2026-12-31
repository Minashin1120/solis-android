package com.solis.sns.domain.settings

/**
 * Local guard for the settings assistant chat. Secret-looking strings (API keys,
 * bearer tokens, long high-entropy tokens) are detected before anything is sent
 * to a model or stored in chat history.
 */
object SettingsInputSanitizer {

    private val secretPatterns: List<Regex> = listOf(
        Regex("""(?i)\b(?:bearer|basic)\s+[A-Za-z0-9._~+/=-]{16,}"""),
        Regex("""\bsk-[A-Za-z0-9_-]{16,}"""),
        Regex("""\bAIza[0-9A-Za-z_-]{20,}"""),
        Regex("""\bxai-[A-Za-z0-9_-]{16,}"""),
        Regex("""\bgsk_[A-Za-z0-9]{16,}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""),
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        Regex("""(?i)\b(?:api[_-]?key|access[_-]?token|secret)[=:\s]+[A-Za-z0-9._-]{16,}"""),
    )

    private val genericLongToken: Regex = Regex(
        """(?<![./])\b(?=[A-Za-z0-9_-]{32,}\b)(?=[A-Za-z0-9_-]*[A-Za-z])(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{32,}\b""",
    )

    fun containsLikelySecret(text: String): Boolean =
        secretPatterns.any { it.containsMatchIn(text) } || genericLongToken.containsMatchIn(text)

    fun redact(text: String): String {
        var out = text
        secretPatterns.forEach { pattern ->
            out = pattern.replace(out, REDACTED)
        }
        out = genericLongToken.replace(out, REDACTED)
        return out
    }

    private const val REDACTED = "[REDACTED]"
}
