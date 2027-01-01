package com.solis.sns.domain.update

/** One rendered block of a Markdown release note. */
sealed interface ReleaseNoteBlock {
    data class Heading(val text: String) : ReleaseNoteBlock
    data class Bullet(val text: String) : ReleaseNoteBlock
    data class Paragraph(val text: String) : ReleaseNoteBlock
}

/**
 * Minimal Markdown parsing for release notes in the fixed template
 * (`## vX.Y.Z` / summary / `### 詳細` / `- ...`). Headings and bullets
 * become styled blocks; anything else (older releases) stays a plain
 * paragraph so legacy notes still display.
 */
object ReleaseNotes {
    fun parse(notes: String): List<ReleaseNoteBlock> =
        notes.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                when {
                    line.startsWith("#") ->
                        ReleaseNoteBlock.Heading(line.trimStart('#').trim())
                    line.startsWith("- ") || line.startsWith("* ") ->
                        ReleaseNoteBlock.Bullet(line.drop(2).trim())
                    else -> ReleaseNoteBlock.Paragraph(line)
                }
            }
            .filter {
                when (it) {
                    is ReleaseNoteBlock.Heading -> it.text.isNotEmpty()
                    is ReleaseNoteBlock.Bullet -> it.text.isNotEmpty()
                    is ReleaseNoteBlock.Paragraph -> it.text.isNotEmpty()
                }
            }
            .toList()
}
