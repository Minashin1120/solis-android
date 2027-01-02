package com.solis.sns.domain.simulation

import java.text.Normalizer

data class GeneratedTextVerdict(
val accepted: Boolean,
val reason: String? = null,
)

/**
* Pre-publish quality guard for generated resident posts. Runs after
* OutputSafetyFilter and before saving: model refusals, meta commentary,
* preaching/summary templates, hashtag spam, and near-duplicate echoes of
* the parent post or recent posts (own or others') are rejected so the
* caller can regenerate instead of publishing bot-like text.
*/
object GeneratedTextGuard {

const val FOREIGN_SCRIPT_REASON = "FOREIGN_SCRIPT"

private val refusalPatterns = listOf(
Regex("申し訳ありませんが.*(対応できません|お答えできません|お手伝いできません|生成できません)"),
Regex("(このクエリ|その質問|このリクエスト|そのリクエスト)には対応できません"),
Regex("お答えすることはできません"),
Regex("I (?:can't|cannot|am unable to) (?:help|assist|comply)", RegexOption.IGNORE_CASE),
Regex("as an AI", RegexOption.IGNORE_CASE),
)

private val metaPatterns = listOf(
Regex("私は(AI|人工知能|言語モデル|チャットボット)"),
Regex("(システムプロンプト|システム指示|出力ルール|生成指示|生成ルール|指示に従って|ペルソナとして|キャラクターとして)"),
Regex("架空の(住民|ユーザー|アカウント)として"),
Regex("(パラメータ|設定画面|設定ファイル|スライダー|プロンプト|アルゴリズム|上限値)"),
Regex("期待値.{0,6}(設定|調整|ファイル|パラメータ)"),
Regex("ペルソナ(情報|設定|進化)"),
Regex("\\b(aggressionCap|rebuttalTendency|adultInterest|instantResponder|notInterestedPostIds|personaJson)\\b"),
)

private val preachingPatterns = listOf(
Regex("みなさん.{0,12}(しましょう|大切|大事|心がけ)"),
Regex("(結論として|要するに|まとめると).{0,20}(大切|大事|重要)"),
Regex("〜?することが(大切|大事|重要)です"),
Regex("(前向きに|ポジティブに)(考え|生き|捉え)ましょう"),
)

fun inspect(
candidate: String,
recentTexts: List<String>,
parentText: String? = null,
allowHashtag: Boolean = false,
): GeneratedTextVerdict {
val text = candidate.trim()
if (text.isBlank()) return GeneratedTextVerdict(false, "EMPTY")

// Residents post in Japanese; a run of letters from another script
// (Thai, Cyrillic, Hangul, Arabic, ...) is model contamination,
// typically an unrelated fragment appended at the end. Reject so the
// caller regenerates instead of publishing it. Latin (English words,
// proper nouns), kana, kanji, digits, emoji and punctuation are fine.
if (hasForeignScriptRun(text)) {
return GeneratedTextVerdict(false, FOREIGN_SCRIPT_REASON)
}

for (pattern in refusalPatterns) {
if (pattern.containsMatchIn(text)) return GeneratedTextVerdict(false, "MODEL_REFUSAL")
}
for (pattern in metaPatterns) {
if (pattern.containsMatchIn(text)) return GeneratedTextVerdict(false, "META_COMMENTARY")
}
for (pattern in preachingPatterns) {
if (pattern.containsMatchIn(text)) return GeneratedTextVerdict(false, "PREACHING_TEMPLATE")
}

val hashtagCount = Regex("#[^\\s#]+").findAll(text).count()
if (hashtagCount > 1 || (hashtagCount == 1 &&!allowHashtag)) {
return GeneratedTextVerdict(false, "HASHTAG_SPAM")
}

// Exact / near echo of the parent post is never a reply.
if (parentText!= null && isEcho(text, parentText)) {
return GeneratedTextVerdict(false, "PARENT_ECHO")
}
// Template collapse: too similar to any recent post (own catchphrases
// or another resident of the same archetype saying the same thing).
for (recent in recentTexts) {
if (isEcho(text, recent)) {
return GeneratedTextVerdict(false, "RECENT_DUPLICATE")
}
}
return GeneratedTextVerdict(true)
}

/**
* True when [text] contains at least two letters from a script other
* than Japanese (hiragana/katakana/han) or Latin. Combining marks of a
* foreign script count with their base letters, so a short foreign
* fragment is caught; a single stray character is tolerated.
*/
fun hasForeignScriptRun(text: String): Boolean {
var foreignLetters = 0
var i = 0
while (i < text.length) {
val codePoint = text.codePointAt(i)
i += Character.charCount(codePoint)
if (!Character.isLetter(codePoint) && Character.getType(codePoint) != Character.NON_SPACING_MARK.toInt()) {
continue
}
when (Character.UnicodeScript.of(codePoint)) {
Character.UnicodeScript.HIRAGANA,
Character.UnicodeScript.KATAKANA,
Character.UnicodeScript.HAN,
Character.UnicodeScript.LATIN,
Character.UnicodeScript.COMMON,
Character.UnicodeScript.INHERITED,
-> Unit
else -> {
foreignLetters++
if (foreignLetters >= 2) return true
}
}
}
return false
}

fun isEcho(candidate: String, other: String): Boolean {
val a = normalizeForCompare(candidate)
val b = normalizeForCompare(other)
if (a.isEmpty() || b.isEmpty()) return false
if (a == b) return true
if (a.length >= 12 && b.contains(a)) return true
if (b.length >= 12 && a.contains(b)) return true
if (similarity(a, b) >= 0.55) return true
// Shared long run = repeated catchphrase/template fragment.
return longestCommonSubstringLength(a, b) >= 16
}

/** Character-bigram Jaccard similarity on normalized text. */
fun similarity(aRaw: String, bRaw: String): Double {
val a = normalizeForCompare(aRaw)
val b = normalizeForCompare(bRaw)
if (a.isEmpty() || b.isEmpty()) return 0.0
if (a == b) return 1.0
val aGrams = bigrams(a)
val bGrams = bigrams(b)
if (aGrams.isEmpty() || bGrams.isEmpty()) return 0.0
val intersection = aGrams.intersect(bGrams).size.toDouble()
val union = aGrams.union(bGrams).size.toDouble()
return if (union == 0.0) 0.0 else intersection / union
}

private fun bigrams(s: String): Set<String> =
if (s.length < 2) setOf(s) else (0 until s.length - 1).map { s.substring(it, it + 2)}.toSet()

private fun longestCommonSubstringLength(a: String, b: String): Int {
if (a.isEmpty() || b.isEmpty()) return 0
val shorter = if (a.length <= b.length) a else b
val longer = if (a.length <= b.length) b else a
var best = 0
// Cap work: posts are short, but guard against pathological input.
val limit = minOf(shorter.length, 280)
for (start in 0 until limit) {
var end = start + best + 1
while (end <= limit && longer.contains(shorter.substring(start, end))) {
best = end - start
end++
}
}
return best
}

private fun normalizeForCompare(text: String): String {
val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
return nfkc
.replace(Regex("#[^\\s#]+"), "")
.replace(Regex("[\\s、。,.!！?？~〜ー…・:：;；「」『』()（）\\[\\]\"'’]"), "")
.replace(Regex("[\\uD800-\\uDFFF]"), "")
}
}
