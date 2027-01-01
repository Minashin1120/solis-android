package com.solis.sns.domain.update

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    @Test
    fun parsesFixedTemplate() {
        val blocks = ReleaseNotes.parse(
            """
            ## v1.2.3
            引用機能を追加。

            ### 詳細
            - 引用投稿
            - 通知
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                ReleaseNoteBlock.Heading("v1.2.3"),
                ReleaseNoteBlock.Paragraph("引用機能を追加。"),
                ReleaseNoteBlock.Heading("詳細"),
                ReleaseNoteBlock.Bullet("引用投稿"),
                ReleaseNoteBlock.Bullet("通知"),
            ),
            blocks,
        )
    }

    @Test
    fun legacyNotesStayParagraphs() {
        assertEquals(
            listOf(ReleaseNoteBlock.Paragraph("Solis Android APK release.")),
            ReleaseNotes.parse("Solis Android APK release."),
        )
    }
}
