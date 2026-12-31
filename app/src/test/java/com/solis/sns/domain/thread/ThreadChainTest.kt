package com.solis.sns.domain.thread

import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadChainTest {

    private fun post(
        id: String,
        replyTo: String? = null,
        hidden: Boolean = false,
    ) = PostEntity(
        id = id,
        authorId = "author_$id",
        content = "post $id",
        replyToPostId = replyTo,
        isHiddenBySafety = hidden,
        createdAt = 1L,
    )

    @Test
    fun `chain runs from root to tapped reply`() {
        val posts = listOf(
            post("root"),
            post("a", replyTo = "root"),
            post("b", replyTo = "a"),
            post("other", replyTo = "root"),
        ).associateBy { it.id }

        assertEquals(
            listOf("root", "a", "b"),
            ThreadChain.ancestorChain(posts, "b").map { it.id },
        )
        assertEquals(
            listOf("root"),
            ThreadChain.ancestorChain(posts, "root").map { it.id },
        )
    }

    @Test
    fun `missing parent stops the chain`() {
        val posts = listOf(post("b", replyTo = "gone")).associateBy { it.id }
        assertEquals(listOf("b"), ThreadChain.ancestorChain(posts, "b").map { it.id })
    }

    @Test
    fun `safety-hidden ancestor is not revealed`() {
        val posts = listOf(
            post("root"),
            post("hidden", replyTo = "root", hidden = true),
            post("b", replyTo = "hidden"),
        ).associateBy { it.id }
        assertEquals(listOf("b"), ThreadChain.ancestorChain(posts, "b").map { it.id })
    }

    @Test
    fun `safety-hidden target is not revealed`() {
        val posts = listOf(
            post("root"),
            post("hidden", replyTo = "root", hidden = true),
        ).associateBy { it.id }
        assertTrue(ThreadChain.ancestorChain(posts, "hidden").isEmpty())
    }

    @Test
    fun `reply cycle terminates`() {
        val posts = listOf(
            post("a", replyTo = "b"),
            post("b", replyTo = "a"),
        ).associateBy { it.id }
        val chain = ThreadChain.ancestorChain(posts, "a")
        assertEquals(listOf("b", "a"), chain.map { it.id })
    }

    @Test
    fun `unknown target yields empty chain`() {
        assertTrue(ThreadChain.ancestorChain(emptyMap(), "nope").isEmpty())
    }
}
