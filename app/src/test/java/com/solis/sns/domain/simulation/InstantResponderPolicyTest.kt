package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.domain.mention.MentionReactionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantResponderPolicyTest {

    private fun account(
        id: String,
        instant: Boolean = false,
        activeHoursJson: String = "[10,11,12]",
        isMuted: Boolean = false,
        isBlocked: Boolean = false,
        isHumanOwner: Boolean = false,
        isExternalAgent: Boolean = false,
    ) = AccountEntity(
        id = id,
        handle = id,
        displayName = id,
        isHumanOwner = isHumanOwner,
        isExternalAgent = isExternalAgent,
        personaJson = """{"instantResponder":$instant}""",
        activeHoursJson = activeHoursJson,
        isMuted = isMuted,
        isBlocked = isBlocked,
        createdAt = 0L,
    )

    @Test
    fun `spawn is rare and capped by population`() {
        assertTrue(InstantResponderPolicy.shouldSpawn(0.0, currentPopulation = 0, existingInstantResponders = 0))
        assertFalse(
            InstantResponderPolicy.shouldSpawn(
                InstantResponderPolicy.SPAWN_PROBABILITY,
                currentPopulation = 0,
                existingInstantResponders = 0,
            ),
        )
        // One instant responder is enough for a small population.
        assertFalse(InstantResponderPolicy.shouldSpawn(0.0, currentPopulation = 5, existingInstantResponders = 1))
        // The absolute ceiling holds even for a large population.
        assertFalse(
            InstantResponderPolicy.shouldSpawn(
                0.0,
                currentPopulation = 500,
                existingInstantResponders = InstantResponderPolicy.MAX_INSTANT_RESPONDERS,
            ),
        )
        assertEquals(1, InstantResponderPolicy.capForPopulation(0))
        assertEquals(3, InstantResponderPolicy.capForPopulation(50))
    }

    @Test
    fun `trait is read from persona json and never applies to owner or external agents`() {
        assertTrue(InstantResponderPolicy.isInstantResponder(account("ai_fast", instant = true)))
        assertFalse(InstantResponderPolicy.isInstantResponder(account("ai_slow")))
        assertFalse(
            InstantResponderPolicy.isInstantResponder(
                account("owner", instant = true, isHumanOwner = true),
            ),
        )
        assertFalse(
            InstantResponderPolicy.isInstantResponder(
                account("mcp", instant = true, isExternalAgent = true),
            ),
        )
        val broken = account("ai_broken", instant = true).copy(personaJson = "not json")
        assertFalse(InstantResponderPolicy.isInstantResponder(broken))
    }

    @Test
    fun `delay is fixed per account within roughly ten seconds`() {
        repeat(200) { i ->
            val delay = InstantResponderPolicy.delayMsFor("ai_$i")
            assertTrue(delay in InstantResponderPolicy.MIN_DELAY_MS..InstantResponderPolicy.MAX_DELAY_MS)
            assertEquals(delay, InstantResponderPolicy.delayMsFor("ai_$i"))
        }
    }

    @Test
    fun `selection respects active hours cooldown exclusion and simultaneous cap`() {
        val now = 10_000_000L
        val fastA = account("ai_a", instant = true)
        val fastB = account("ai_b", instant = true)
        val nightOwl = account("ai_night", instant = true, activeHoursJson = "[0,1,2]")
        val muted = account("ai_muted", instant = true, isMuted = true)
        val normal = account("ai_normal")
        val all = listOf(fastA, fastB, nightOwl, muted, normal)

        val selected = InstantResponderPolicy.selectResponders(all, hour = 11, nowMs = now)
        assertEquals(InstantResponderPolicy.MAX_SIMULTANEOUS, selected.size)
        assertTrue(selected.single().id in setOf("ai_a", "ai_b"))

        // Outside the fixed active hours nobody instant-responds.
        assertTrue(InstantResponderPolicy.selectResponders(all, hour = 5, nowMs = now).isEmpty())

        // Cooldown and exclusion remove candidates.
        val cooled = InstantResponderPolicy.selectResponders(
            all,
            hour = 11,
            nowMs = now,
            lastReactionAtByAccount = mapOf("ai_a" to now - 1_000L, "ai_b" to now - 1_000L),
        )
        assertTrue(cooled.isEmpty())
        val excluded = InstantResponderPolicy.selectResponders(
            all,
            hour = 11,
            nowMs = now,
            excludeAccountIds = setOf("ai_a", "ai_b"),
        )
        assertTrue(excluded.isEmpty())
    }

    @Test
    fun `mention due check accepts the shorter instant delay`() {
        val created = 1_000_000L
        assertFalse(MentionReactionPolicy.isDue(created, created + 10_000L, forceDue = false))
        assertTrue(
            MentionReactionPolicy.isDue(
                created,
                created + 10_000L,
                forceDue = false,
                minDelayMs = InstantResponderPolicy.MAX_DELAY_MS,
            ),
        )
    }
}
