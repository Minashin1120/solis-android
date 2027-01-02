package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnalysisContextPolicyTest {
    private fun post(id: String, hidden: Boolean = false) = PostEntity(
        id = id, authorId = "a", content = id,
        isHiddenBySafety = hidden, createdAt = 0L,
    )

    @Test
    fun hiddenAncestorTruncatesChain() {
        val chain = listOf(post("parent"), post("hidden", hidden = true), post("root"))
        assertEquals(listOf("parent"), AnalysisContextPolicy.visibleAncestors(chain).map { it.id })
    }

    @Test
    fun hiddenQuotedAndSiblingsExcluded() {
        assertNull(AnalysisContextPolicy.visibleQuoted(post("q", hidden = true)))
        assertEquals(
            listOf("ok"),
            AnalysisContextPolicy.visibleSiblings(listOf(post("ok"), post("ng", hidden = true))).map { it.id },
        )
    }
}
