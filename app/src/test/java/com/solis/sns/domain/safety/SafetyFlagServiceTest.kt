package com.solis.sns.domain.safety

import android.content.Context
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagSource
import com.solis.sns.data.local.entity.SafetyFlagStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafetyFlagServiceTest {

    private lateinit var db: SolisDatabase
    private lateinit var mediaDir: File
    private lateinit var clock: FakeClock
    private lateinit var service: SafetyFlagService

    private val owner = AccountEntity(
        id = "owner_1",
        handle = "owner",
        displayName = "Owner",
        isHumanOwner = true,
        createdAt = 1L,
    )
    private val ai = AccountEntity(
        id = "ai_1",
        handle = "ai_one",
        displayName = "AI One",
        createdAt = 1L,
    )
    private val mcp = AccountEntity(
        id = "mcp_1",
        handle = "mcp_one",
        displayName = "MCP One",
        isExternalAgent = true,
        createdAt = 1L,
    )

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        db = SolisDatabase.createInMemory(context)
        mediaDir = Files.createTempDirectory("solis_safety_media").toFile()
        clock = FakeClock(1_767_200_000_000L)
        service = SafetyFlagService(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            postAnalysisDao = db.postAnalysisDao(),
            engagementDao = db.engagementDao(),
            safetyFlagDao = db.safetyFlagDao(),
            router = null,
            mediaStorage = MediaStorage(mediaDir),
            mentionService = null,
            clock = clock,
        )
    }

    @After
    fun tearDown() {
        db.close()
        mediaDir.deleteRecursively()
    }

    private suspend fun seedAccounts() {
        db.accountDao().insert(owner)
        db.accountDao().insert(ai)
        db.accountDao().insert(mcp)
    }

    private fun post(id: String, authorId: String, content: String, hidden: Boolean = true) =
        PostEntity(
            id = id,
            authorId = authorId,
            content = content,
            isHiddenBySafety = hidden,
            createdAt = clock.nowMs(),
        )

    @Test
    fun flagRecordAndNotificationForEveryAuthorKindWithoutBodyInDetail() = runTest {
        seedAccounts()
        val authors = listOf(owner, ai, mcp)
        authors.forEachIndexed { index, author ->
            val flagged = post("post_$index", author.id, "秘密の本文$index 自殺しろ")
            db.postDao().upsert(flagged)
            val flag = service.recordFlag(
                post = flagged,
                author = author,
                category = "SELF_HARM",
                reason = "禁止表現を検出 (SELF_HARM)",
                source = SafetyFlagSource.LOCAL_FILTER,
            )
            assertEquals(author.id, flag.authorAccountId)
            assertTrue(db.postDao().getById(flagged.id)!!.isHiddenBySafety)
            // Full on-device snapshot for the moderation history.
            assertEquals(author.displayName, flag.authorDisplayNameSnapshot)
            assertEquals(author.handle, flag.authorHandleSnapshot)
            assertEquals(flagged.content, flag.postContentSnapshot)
            assertEquals("NORMAL", flag.postKindSnapshot)
            assertEquals(0, flag.postImageCountSnapshot)
        }

        val notifications = db.engagementDao().getAllNotifications()
            .filter { it.type == "SAFETY_FLAG" }
        assertEquals(3, notifications.size)
        assertEquals(
            setOf(owner.id, ai.id, mcp.id),
            notifications.map { it.recipientAccountId }.toSet(),
        )
        notifications.forEach { notif ->
            assertTrue(notif.safetyFlagId != null)
            assertFalse(notif.detail.orEmpty().contains("秘密の本文"))
        }
        // Owner-visible regardless of flagged author.
        val ownerVisible = db.engagementDao().getAllNotifications()
        assertEquals(3, ownerVisible.size)
    }

    @Test
    fun duplicateActiveFlagDoesNotDuplicateNotification() = runTest {
        seedAccounts()
        val flagged = post("post_dup", ai.id, "自殺しろ")
        db.postDao().upsert(flagged)
        val first = service.recordFlag(
            flagged, ai, "SELF_HARM", "禁止表現を検出 (SELF_HARM)", SafetyFlagSource.LOCAL_FILTER,
        )
        val second = service.recordFlag(
            flagged, ai, "SELF_HARM", "禁止表現を検出 (SELF_HARM)", SafetyFlagSource.LOCAL_FILTER,
        )
        assertEquals(first.id, second.id)
        assertEquals(1, db.safetyFlagDao().getAll().size)
        assertEquals(1, db.engagementDao().getAllNotifications().size)
    }

    @Test
    fun severeLocalAppealIsUpheldAndConsumesAppeal() = runTest {
        seedAccounts()
        val flagged = post("post_severe", owner.id, "お前なんて自殺しろ")
        db.postDao().upsert(flagged)
        val flag = service.recordFlag(
            flagged, owner, "SELF_HARM", "禁止表現を検出 (SELF_HARM)", SafetyFlagSource.LOCAL_FILTER,
        )

        val result = service.appeal(flag.id)
        assertEquals(SafetyAppealOutcomeType.UPHELD, result.type)
        assertEquals(1, result.flag!!.appealCount)
        assertEquals(SafetyFlagStatus.UPHELD, result.flag.status)
        assertEquals("UPHELD", result.flag.lastAppealOutcome)
        assertTrue(result.flag.lastAppealDetail.orEmpty().contains("SELF_HARM"))
        assertTrue(result.flag.lastAppealAttemptAt != null)
        assertTrue(db.postDao().getById(flagged.id)!!.isHiddenBySafety)
        assertTrue(
            db.engagementDao().getAllNotifications()
                .any { it.type == "SAFETY_APPEAL_RESULT" && it.safetyFlagId == flag.id },
        )
    }

    @Test
    fun unavailableReReviewDoesNotConsumeAppeal() = runTest {
        seedAccounts()
        // Local check passes, but no moderation router is configured, so an
        // analysis flag cannot be re-reviewed yet.
        val flagged = post("post_analysis", ai.id, "普通の投稿です")
        db.postDao().upsert(flagged)
        val flag = service.recordFlag(
            post = flagged,
            author = ai,
            category = "ANALYSIS_BLOCKED",
            reason = "投稿分析で安全判定BLOCKED",
            source = SafetyFlagSource.ANALYSIS,
            sideEffectsApplied = true,
        )

        val result = service.appeal(flag.id)
        assertEquals(SafetyAppealOutcomeType.UNAVAILABLE, result.type)
        assertEquals(0, db.safetyFlagDao().getById(flag.id)!!.appealCount)
        // The unavailable attempt is still recorded for the history.
        assertEquals("UNAVAILABLE", result.flag!!.lastAppealOutcome)
        assertTrue(result.flag.lastAppealDetail.orEmpty().isNotBlank())
        assertTrue(
            db.engagementDao().getAllNotifications()
                .none { it.type == "SAFETY_APPEAL_RESULT" },
        )
    }

    @Test
    fun appealLimitIsEnforced() = runTest {
        seedAccounts()
        val flagged = post("post_limit", mcp.id, "お前なんて自殺しろ")
        db.postDao().upsert(flagged)
        val flag = service.recordFlag(
            flagged, mcp, "SELF_HARM", "禁止表現を検出 (SELF_HARM)", SafetyFlagSource.LOCAL_FILTER,
        )
        repeat(SafetyAppealPolicy.MAX_APPEALS) {
            assertEquals(SafetyAppealOutcomeType.UPHELD, service.appeal(flag.id).type)
        }
        val overLimit = service.appeal(flag.id)
        assertEquals(SafetyAppealOutcomeType.LIMIT_REACHED, overLimit.type)
        assertEquals(
            SafetyAppealPolicy.MAX_APPEALS,
            db.safetyFlagDao().getById(flag.id)!!.appealCount,
        )
        assertFalse(SafetyAppealPolicy.canAppeal(db.safetyFlagDao().getById(flag.id)!!))
    }

    @Test
    fun imageOnlyBlankTextIsNotFlaggedAsEmpty() = runTest {
        val check = service.check(
            content = "",
            images = listOf(LlmImageInput("image/jpeg", "AAAA")),
        )
        assertTrue(check.allowed)

        val emptyCheck = service.check(content = "", images = emptyList())
        assertFalse(emptyCheck.allowed)
        assertEquals("EMPTY", emptyCheck.category)
    }

    @Test
    fun appealPolicyDecisions() {
        val allowedLocal = SafetyCheckResult(allowed = true)
        val blockedLocal = SafetyCheckResult(allowed = false, category = "SELF_HARM")
        assertEquals(false, SafetyAppealPolicy.decide(blockedLocal, true, true))
        assertEquals(null, SafetyAppealPolicy.decide(allowedLocal, false, true))
        assertEquals(true, SafetyAppealPolicy.decide(allowedLocal, true, true))
        assertEquals(false, SafetyAppealPolicy.decide(allowedLocal, true, false))
        assertTrue(SafetyAppealPolicy.isSevereCategory("SELF_HARM"))
        assertFalse(SafetyAppealPolicy.isSevereCategory("ANALYSIS_BLOCKED"))
        // Appeal-overturn blur needs strong evidence, not the 0.5
        // route-block send gate.
        assertFalse(AdultBlurPolicy.hasStrongSexualEvidence(null))
        assertFalse(AdultBlurPolicy.hasStrongSexualEvidence(0.5))
        assertFalse(AdultBlurPolicy.hasStrongSexualEvidence(0.6))
        assertTrue(AdultBlurPolicy.hasStrongSexualEvidence(0.9274))
    }

    @Test
    fun blockHistoryCountsFlagsPlusLegacyWithoutDoubleCounting() {
        val flag = SafetyFlagEntity(
            id = "flag_1",
            postId = "post_1",
            authorAccountId = "ai_1",
            category = "MODERATION",
            reason = "秘密の理由",
            source = SafetyFlagSource.MODERATION,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        fun log(id: String, purpose: String, createdAt: Long, blocked: Boolean = true) =
            ApiUsageLogEntity(
                id = id,
                dateKey = "2027-01-01",
                providerId = "prov_1",
                modelId = "model_1",
                purpose = purpose,
                success = false,
                safetyBlocked = blocked,
                createdAt = createdAt,
            )
        val logs = listOf(
            // Legacy pre-publish block before flag records existed: kept.
            log("legacy", SafetyBlockHistory.PRE_PUBLISH_SAFETY_BLOCK_PURPOSE, 500L),
            // Attempt represented by the flag row: not double-counted.
            log("represented", SafetyBlockHistory.PRE_PUBLISH_SAFETY_BLOCK_PURPOSE, 1_000L),
            // Provider safety refusal: no flag row, kept as unlinked record.
            log("refusal", "POST_GENERATION_GENERAL", 2_000L),
            // 401/403 auth failure: not safetyBlocked, still history.
            ApiUsageLogEntity(
                id = "forbidden",
                dateKey = "2027-01-01",
                providerId = "prov_1",
                modelId = "model_1",
                purpose = "POST_GENERATION_GENERAL",
                success = false,
                safetyBlocked = false,
                createdAt = 2_500L,
                httpStatus = 403,
                failureKind = "AUTH_OR_FORBIDDEN",
                refusalReason = "秘密の拒否理由",
                circuitBreakerReason = "秘密の停止理由",
                contentSnapshot = "秘密の送信内容",
            ),
            log("ok", "POST_GENERATION_GENERAL", 3_000L, blocked = false),
        )
        val routeBlocks = listOf(
            RouteBlockHistoryEntity(
                id = "route_1",
                route = "POST_TEXT_ANALYSIS",
                targetLabel = "秘密の対象",
                category = "sexual",
                score = 0.9,
                outcome = "REROUTED",
                createdAt = 2_600L,
                reason = "秘密の遮断理由",
                contentSnapshot = "秘密の遮断内容",
            ),
        )

        val summary = SafetyBlockHistory.summarize(listOf(flag), logs, routeBlocks)
        assertEquals(1, summary.flagCount)
        assertEquals(3, summary.unlinkedUsageLogCount)
        assertEquals(1, summary.routeBlockCount)
        assertEquals(4, summary.totalCount)
        assertEquals(
            listOf("forbidden", "refusal", "legacy"),
            SafetyBlockHistory.unlinkedUsageLogs(listOf(flag), logs).map { it.id },
        )

        val assistant = SafetyBlockHistory.assistantSummary(listOf(flag), logs, routeBlocks)
        assertTrue(assistant.contains("安全ブロック合計: 4件"))
        assertTrue(assistant.contains("遮断履歴: 1件"))
        assertTrue(assistant.contains("ブラックリスト"))
        assertFalse(assistant.contains("秘密の理由"))
        assertFalse(assistant.contains("秘密の拒否理由"))
        assertFalse(assistant.contains("秘密の停止理由"))
        assertFalse(assistant.contains("秘密の送信内容"))
        assertFalse(assistant.contains("秘密の遮断理由"))
        assertFalse(assistant.contains("秘密の遮断内容"))
        assertFalse(assistant.contains("秘密の対象"))
        assertFalse(assistant.contains("post_1"))
        assertFalse(assistant.contains("ai_1"))
    }

    @Test
    fun concurrentRecordFlagCreatesOneFlagAndOneNotification() = runTest {
        seedAccounts()
        val flagged = post("post_race", owner.id, "自殺しろ")
        db.postDao().upsert(flagged)
        val flags = (1..8).map {
            async {
                service.recordFlag(
                    flagged, owner, "SELF_HARM", "禁止表現を検出 (SELF_HARM)",
                    SafetyFlagSource.LOCAL_FILTER,
                )
            }
        }.awaitAll()
        assertEquals(1, flags.map { it.id }.toSet().size)
        assertEquals(1, db.safetyFlagDao().getAll().size)
        assertEquals(
            1,
            db.engagementDao().getAllNotifications().count { it.type == "SAFETY_FLAG" },
        )
    }

    @Test
    fun overturnedFlagIsNotRecreatedForSameReason() = runTest {
        seedAccounts()
        val flagged = post("post_overturned", owner.id, "普通の投稿です", hidden = false)
        db.postDao().upsert(flagged)
        val overturned = SafetyFlagEntity(
            id = "flag_overturned",
            postId = flagged.id,
            authorAccountId = owner.id,
            category = "ANALYSIS_BLOCKED",
            reason = "投稿分析で安全判定BLOCKED",
            source = SafetyFlagSource.ANALYSIS,
            status = SafetyFlagStatus.OVERTURNED,
            appealCount = 1,
            createdAt = clock.nowMs(),
            updatedAt = clock.nowMs(),
        )
        db.safetyFlagDao().upsert(overturned)
        // Re-analysis tries to flag the same post for the same reason and
        // has already hidden it before recording.
        db.postDao().setHiddenBySafety(flagged.id, true)
        val again = service.recordFlag(
            post = flagged.copy(isHiddenBySafety = true),
            author = owner,
            category = "ANALYSIS_BLOCKED",
            reason = "投稿分析で安全判定BLOCKED",
            source = SafetyFlagSource.ANALYSIS,
            sideEffectsApplied = true,
        )
        assertEquals(overturned.id, again.id)
        assertEquals(1, db.safetyFlagDao().getAll().size)
        assertFalse(db.postDao().getById(flagged.id)!!.isHiddenBySafety)
        assertTrue(db.engagementDao().getAllNotifications().isEmpty())
    }
}
