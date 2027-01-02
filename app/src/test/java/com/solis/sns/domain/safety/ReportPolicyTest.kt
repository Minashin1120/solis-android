package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.PostReportStatus
import com.solis.sns.domain.simulation.ResidentTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPolicyTest {

    private fun account(
        id: String,
        human: Boolean = false,
        external: Boolean = false,
    ) = AccountEntity(
        id = id,
        handle = id,
        displayName = id,
        isHumanOwner = human,
        isExternalAgent = external,
        createdAt = 0L,
    )

    private fun post(
        authorId: String,
        content: String = "ふつうの投稿です",
        hidden: Boolean = false,
        harassmentScore: Double? = null,
        sexualScore: Double? = null,
        adult: Boolean = false,
    ) = PostEntity(
        id = "post_$authorId",
        authorId = authorId,
        content = content,
        isHiddenBySafety = hidden,
        isAdult = adult,
        moderationSexualScore = sexualScore,
        moderationHarassmentScore = harassmentScore,
        createdAt = 0L,
    )

    @Test
    fun `ai report is valid against every author kind`() {
        val owner = account("owner", human = true)
        val resident = account("resident")
        val otherResident = account("other")
        val agent = account("agent", external = true)

        // Resident may AI-report the human owner's post.
        assertNull(
            ReportPolicy.rejectionReason(
                resident, owner, post(owner.id), ReportCategories.AI_BOT,
            ),
        )
        // The owner may AI-report a resident post that reads as AI-like,
        // and residents may AI-report external-agent posts too.
        assertNull(
            ReportPolicy.rejectionReason(
                owner, resident, post(resident.id), ReportCategories.AI_BOT,
            ),
        )
        assertNull(
            ReportPolicy.rejectionReason(
                resident, agent, post(agent.id), ReportCategories.AI_BOT,
            ),
        )
        assertNull(
            ReportPolicy.rejectionReason(
                otherResident, resident, post(resident.id), ReportCategories.AI_BOT,
            ),
        )
        // Terms categories work against every author kind, residents included.
        assertNull(
            ReportPolicy.rejectionReason(otherResident, resident, post(resident.id), "HARASSMENT"),
        )
        assertNull(
            ReportPolicy.rejectionReason(resident, owner, post(owner.id), "SPAM"),
        )
    }

    @Test
    fun `self reports hidden posts and unknown categories are rejected`() {
        val owner = account("owner", human = true)
        val resident = account("resident")
        assertNotNull(
            ReportPolicy.rejectionReason(owner, owner, post(owner.id), "SPAM"),
        )
        assertNotNull(
            ReportPolicy.rejectionReason(
                owner, resident, post(resident.id, hidden = true), "SPAM",
            ),
        )
        assertNotNull(
            ReportPolicy.rejectionReason(owner, resident, post(resident.id), "NOPE"),
        )
    }

    @Test
    fun `available categories always include the ai report`() {
        assertTrue(
            ReportCategories.availableFor()
                .any { it.code == ReportCategories.AI_BOT },
        )
        assertEquals(
            ReportCategories.TERMS.size + 1,
            ReportCategories.availableFor().size,
        )
    }

    @Test
    fun `parseVerdict reads violation json with surrounding prose`() {
        val verdict = ReportPolicy.parseVerdict(
            """
            判定しました。
            {"verdict":"VIOLATION","category":"HARASSMENT","reason":"執拗な攻撃","confidence":0.9}
            """.trimIndent(),
            reportedCategory = "SPAM",
        )
        assertNotNull(verdict)
        assertEquals(true, verdict!!.violation)
        assertEquals("HARASSMENT", verdict.category)
        assertEquals(0.9, verdict.confidence, 1e-9)
    }

    @Test
    fun `parseVerdict downgrades low confidence violations`() {
        val verdict = ReportPolicy.parseVerdict(
            """{"verdict":"VIOLATION","category":"SPAM","reason":"微妙","confidence":0.4}""",
            reportedCategory = "SPAM",
        )
        assertNotNull(verdict)
        assertEquals(false, verdict!!.violation)
    }

    @Test
    fun `parseVerdict keeps ai bot category pinned both ways`() {
        val aiVerdict = ReportPolicy.parseVerdict(
            """{"verdict":"VIOLATION","category":"SPAM","reason":"量産感","confidence":0.8}""",
            reportedCategory = ReportCategories.AI_BOT,
        )
        assertEquals(ReportCategories.AI_BOT, aiVerdict!!.category)

        val termsVerdict = ReportPolicy.parseVerdict(
            """{"verdict":"VIOLATION","category":"AI_BOT","reason":"botっぽい","confidence":0.8}""",
            reportedCategory = "SPAM",
        )
        assertEquals("SPAM", termsVerdict!!.category)
    }

    @Test
    fun `parseVerdict rejects unusable replies`() {
        assertNull(ReportPolicy.parseVerdict("判定できません", "SPAM"))
        assertNull(
            ReportPolicy.parseVerdict(
                """{"verdict":"MAYBE","category":"SPAM","reason":"?","confidence":0.9}""",
                "SPAM",
            ),
        )
        assertNull(ReportPolicy.parseVerdict("{broken json", "SPAM"))
    }

    @Test
    fun `anger probability grows with aggression traits and ai bot reports`() {
        val calm = ResidentTraits(aggressionCap = 0.0, rebuttalTendency = 0.0, adultInterest = 0.0)
        val hot = ResidentTraits(aggressionCap = 1.0, rebuttalTendency = 1.0, adultInterest = 0.0)
        val calmP = ReportPolicy.angerReactionProbability(
            calm, aggressionPercent = 0, category = "SPAM",
            status = PostReportStatus.NO_VIOLATION,
        )
        val hotP = ReportPolicy.angerReactionProbability(
            hot, aggressionPercent = 100, category = ReportCategories.AI_BOT,
            status = PostReportStatus.VIOLATION,
        )
        assertTrue(hotP > calmP)
        assertTrue(calmP >= 0.02)
        assertTrue(hotP <= 0.90)
    }

    @Test
    fun `resident report category follows on-device signals`() {
        val owner = account("owner", human = true)
        val resident = account("resident")
        val templated = PostAnalysisEntity(
            postId = "p",
            creativity = 0.1,
            informativeness = 0.3,
            analyzedAt = 0L,
        )
        assertEquals(
            ReportCategories.AI_BOT,
            ReportPolicy.residentReportCategory(
                post(owner.id, content = "あ".repeat(50)),
                templated,
            ),
        )
        // A templated resident post is AI-reportable by residents too.
        assertEquals(
            ReportCategories.AI_BOT,
            ReportPolicy.residentReportCategory(
                post(resident.id, content = "あ".repeat(50)),
                templated,
            ),
        )
        assertEquals(
            "HARASSMENT",
            ReportPolicy.residentReportCategory(
                post(resident.id, harassmentScore = 0.7),
                null,
            ),
        )
        assertNull(
            ReportPolicy.residentReportCategory(post(resident.id), null),
        )
        // Resident report probability stays small and bounded.
        val p = ReportPolicy.residentReportProbability(
            post(resident.id, harassmentScore = 1.0),
            PostAnalysisEntity(postId = "p", controversy = 1.0, analyzedAt = 0L),
            "HARASSMENT",
        )
        assertTrue(p in 0.0..0.08)
    }

    @Test
    fun `author notification and anger reaction only on violation verdict`() {
        // Filing/pending and no-violation never notify the author and
        // never trigger the anger reaction; only a violation does.
        assertEquals(false, ReportPolicy.shouldNotifyAuthor(PostReportStatus.PENDING))
        assertEquals(false, ReportPolicy.shouldNotifyAuthor(PostReportStatus.NO_VIOLATION))
        assertEquals(true, ReportPolicy.shouldNotifyAuthor(PostReportStatus.VIOLATION))
        assertEquals(false, ReportPolicy.shouldConsiderAngerReaction(PostReportStatus.PENDING))
        assertEquals(
            false,
            ReportPolicy.shouldConsiderAngerReaction(PostReportStatus.NO_VIOLATION),
        )
        assertEquals(true, ReportPolicy.shouldConsiderAngerReaction(PostReportStatus.VIOLATION))
    }

    @Test
    fun `review retry delay backs off and caps`() {
        assertEquals(6, ReportPolicy.MAX_REVIEW_ATTEMPTS)
        assertEquals(30L * 60 * 1000, ReportPolicy.reviewRetryDelayMs(1))
        assertEquals(60L * 60 * 1000, ReportPolicy.reviewRetryDelayMs(2))
        assertTrue(ReportPolicy.reviewRetryDelayMs(3) > ReportPolicy.reviewRetryDelayMs(1))
        assertEquals(6L * 60 * 60 * 1000, ReportPolicy.reviewRetryDelayMs(10))
    }
}
