package com.solis.sns.domain.thread

import com.solis.sns.data.local.entity.PostEntity

/**
 * Builds the ancestor chain for a post detail screen: root post first,
 * tapped post last, following [PostEntity.replyToPostId] upwards.
 *
 * Safety-hidden ancestors are not revealed: the chain stops below them.
 * Missing parents and reply cycles terminate the walk instead of looping.
 */
object ThreadChain {

    fun ancestorChain(postsById: Map<String, PostEntity>, targetPostId: String): List<PostEntity> {
        val target = postsById[targetPostId]?.takeUnless { it.isHiddenBySafety }
            ?: return emptyList()
        val chain = mutableListOf(target)
        val visited = mutableSetOf(target.id)
        var current = target
        while (true) {
            val parentId = current.replyToPostId ?: break
            if (parentId in visited) break
            val parent = postsById[parentId] ?: break
            if (parent.isHiddenBySafety) break
            chain.add(parent)
            visited.add(parent.id)
            current = parent
        }
        return chain.asReversed()
    }
}
