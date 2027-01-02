package com.solis.sns.domain.update

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppUpdateTest {

    @Test
    fun `version parsing accepts tags and android version names`() {
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("v1.2.3"))
        assertEquals(AppVersion(1, 2, 0), AppVersion.parse("1.2"))
        assertEquals(AppVersion(1, 0, 1, listOf("debug")), AppVersion.parse("1.0.1-debug"))
        assertEquals(AppVersion(2, 0, 0), AppVersion.parse("v2.0.0+build.5"))
        assertNull(AppVersion.parse("release-1.2.3"))
        assertNull(AppVersion.parse("v1.x.3"))
        assertNull(AppVersion.parse(""))
    }

    @Test
    fun `version comparison orders releases and prereleases`() {
        assertTrue(AppVersion.parse("v1.0.2")!! > AppVersion.parse("1.0.1")!!)
        assertTrue(AppVersion.parse("v1.1.0")!! > AppVersion.parse("1.0.9")!!)
        assertTrue(AppVersion.parse("v2.0.0")!! > AppVersion.parse("1.99.99")!!)
        assertTrue(AppVersion.parse("v1.0.0")!! > AppVersion.parse("1.0.0-beta.2")!!)
        assertTrue(AppVersion.parse("v1.0.0-beta.10")!! > AppVersion.parse("1.0.0-beta.2")!!)
        assertTrue(AppVersion.parse("v1.0.0-alpha")!! < AppVersion.parse("1.0.0-alpha.1")!!)
        assertEquals(0, AppVersion.parse("v1.0.1")!!.compareTo(AppVersion.parse("1.0.1+ci")!!))
    }

    @Test
    fun `github release parser selects apk and checksum assets`() {
        val release = GitHubReleaseParser.parseLatestRelease(
            """
            {
              "tag_name": "v1.2.3",
              "name": "Solis v1.2.3",
              "body": "notes",
              "html_url": "https://github.com/Minashin1120/solis-android/releases/tag/v1.2.3",
              "published_at": "2027-01-01T00:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://github.com/example/SHA256SUMS.txt",
                  "size": 84
                },
                {
                  "name": "solis-v1.2.3.apk",
                  "browser_download_url": "https://github.com/example/solis-v1.2.3.apk",
                  "size": 123456
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals(AppVersion(1, 2, 3), release.version)
        assertEquals("solis-v1.2.3.apk", release.apkAsset.name)
        assertEquals(123456L, release.apkAsset.sizeBytes)
        assertEquals("SHA256SUMS.txt", release.checksumAsset.name)
        assertEquals("notes", release.notes)
    }

    @Test
    fun `github release parser rejects missing apk or checksum`() {
        assertUpdateFails {
            GitHubReleaseParser.parseLatestRelease(
                """{"tag_name":"v1.2.3","html_url":"https://github.com/x","assets":[]}""",
            )
        }
        assertUpdateFails {
            GitHubReleaseParser.parseLatestRelease(
                """
                {
                  "tag_name": "v1.2.3",
                  "html_url": "https://github.com/x",
                  "assets": [
                    {"name":"solis-v1.2.3.apk","browser_download_url":"https://github.com/a.apk","size":1}
                  ]
                }
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `release history parser keeps published entries and skips drafts`() {
        val entries = GitHubReleaseParser.parseReleaseHistory(
            """
            [
              {
                "tag_name": "v1.2.3",
                "name": "Solis v1.2.3",
                "body": "new notes",
                "html_url": "https://github.com/Minashin1120/solis-android/releases/tag/v1.2.3",
                "published_at": "2027-01-02T00:00:00Z",
                "draft": false,
                "prerelease": false
              },
              {
                "tag_name": "v1.2.4",
                "name": "draft",
                "body": "hidden",
                "html_url": "https://github.com/Minashin1120/solis-android/releases/tag/v1.2.4",
                "published_at": null,
                "draft": true,
                "prerelease": false
              },
              {
                "tag_name": "v1.2.2",
                "name": "Solis v1.2.2",
                "body": "",
                "html_url": "https://github.com/Minashin1120/solis-android/releases/tag/v1.2.2",
                "published_at": "2027-01-01T00:00:00Z",
                "draft": false,
                "prerelease": false
              },
              { "tag_name": "not-a-version", "html_url": "https://github.com/x" }
            ]
            """.trimIndent(),
        )

        assertEquals(listOf("v1.2.3", "v1.2.2"), entries.map { it.tagName })
        assertEquals("new notes", entries[0].notes)
        assertEquals("", entries[1].notes)
    }

    @Test
    fun `release history parser rejects non array response`() {
        assertUpdateFails {
            GitHubReleaseParser.parseReleaseHistory("""{"tag_name":"v1.2.3"}""")
        }
    }

    @Test
    fun `sha256 sums parser handles sha256sum output`() {
        val hash = "a".repeat(64)
        val other = "b".repeat(64)
        val parsed = Sha256Sums.parse(
            """
            # comment
            $hash  solis-v1.2.3.apk
            $other *release-dist/other.apk
            not a checksum line
            """.trimIndent(),
        )

        assertEquals(hash, parsed["solis-v1.2.3.apk"])
        assertEquals(other, parsed["other.apk"])
        assertEquals(hash, Sha256Sums.expectedHash("$hash  solis-v1.2.3.apk", "solis-v1.2.3.apk"))
        assertNull(Sha256Sums.expectedHash("$hash  solis-v1.2.3.apk", "missing.apk"))
    }

    @Test
    fun `sha256 verification matches known digest`() {
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, Sha256Sums.sha256Hex(ByteArrayInputStream("abc".toByteArray())))

        val file = File.createTempFile("solis-update-test", ".apk")
        try {
            file.writeText("abc")
            assertTrue(Sha256Sums.matches(file, expected.uppercase()))
            assertFalse(Sha256Sums.matches(file, "0".repeat(64)))
        } finally {
            file.delete()
        }
    }


    @Test
    fun `automatic update check gate throttles foreground rechecks and warm launches`() {
        val gate = AppUpdateAutoCheckGate()
        val foregroundInterval = AppUpdateAutoCheckGate.SUCCESS_INTERVAL_MS
        val launchInterval = AppUpdateAutoCheckGate.LAUNCH_INTERVAL_MS

        // Cold start always checks; a second claim while in flight does not.
        assertTrue(gate.tryClaim(nowMs = 1_000L, isLaunch = true))
        assertFalse(gate.tryClaim(nowMs = 2_000L, isLaunch = false))
        gate.recordSuccess(nowMs = 3_000L)

        // Warm launch within launch interval is throttled, but allowed once
        // the shorter launch interval passes (well before the foreground interval).
        assertFalse(gate.tryClaim(nowMs = 3_000L + launchInterval - 1, isLaunch = true))
        assertTrue(gate.tryClaim(nowMs = 3_000L + launchInterval, isLaunch = true))
        gate.recordSuccess(nowMs = 3_000L + launchInterval)

        val secondSuccess = 3_000L + launchInterval
        // Foreground return within the foreground interval does not re-check...
        assertFalse(gate.tryClaim(nowMs = secondSuccess + foregroundInterval - 1, isLaunch = false))
        // ...but after it, it does (the process may live for days).
        assertTrue(gate.tryClaim(nowMs = secondSuccess + foregroundInterval, isLaunch = false))
        gate.recordSuccess(nowMs = secondSuccess + foregroundInterval)
    }

    @Test
    fun `automatic update check gate retries failures with short backoff`() {
        val gate = AppUpdateAutoCheckGate()
        assertTrue(gate.tryClaim(nowMs = 0L, isLaunch = true))

        // First failure: retry quickly (10s) so startup network blips recover.
        val firstDelay = gate.recordFailure(nowMs = 0L)
        assertEquals(10_000L, firstDelay)
        assertFalse(gate.tryClaim(nowMs = 9_999L, isLaunch = false))
        assertTrue(gate.tryClaim(nowMs = 10_000L, isLaunch = false))

        // Backoff grows per consecutive failure.
        assertEquals(20_000L, gate.recordFailure(nowMs = 10_000L))
        assertFalse(gate.tryClaim(nowMs = 10_000L + 19_999L, isLaunch = false))
        assertTrue(gate.tryClaim(nowMs = 10_000L + 20_000L, isLaunch = false))
        assertEquals(40_000L, gate.recordFailure(nowMs = 30_000L))
        assertTrue(gate.tryClaim(nowMs = 30_000L + 40_000L, isLaunch = false))

        // Retry budget exhausted: no scheduled retry, but a later
        // foreground return after backoff (or a fresh launch) can still claim.
        assertNull(gate.recordFailure(nowMs = 70_000L))
        assertFalse(gate.tryClaim(nowMs = 70_000L + 79_999L, isLaunch = false))
        assertTrue(gate.tryClaim(nowMs = 70_000L + 80_000L, isLaunch = false))

        // A success resets the failure streak and restores the normal throttle.
        gate.recordSuccess(nowMs = 150_000L)
        assertFalse(gate.tryClaim(nowMs = 150_000L + 10_000L, isLaunch = false))
    }

    @Test
    fun `warm launch retries immediately after non-rate-limit failure`() {
        val gate = AppUpdateAutoCheckGate()
        assertTrue(gate.tryClaim(nowMs = 0L, isLaunch = true))
        gate.recordFailure(nowMs = 0L)

        // Foreground return waits for backoff, but a fresh launch retries immediately.
        assertFalse(gate.tryClaim(nowMs = 1_000L, isLaunch = false))
        assertTrue(gate.tryClaim(nowMs = 1_000L, isLaunch = true))
        gate.recordSuccess(nowMs = 1_000L)
    }

    @Test
    fun `automatic update check gate honours rate limit reset even on launch`() {
        val gate = AppUpdateAutoCheckGate()
        assertTrue(gate.tryClaim(nowMs = 0L, isLaunch = true))

        // GitHub says the quota resets in 10 minutes: retry then, and do
        // not claim before that even on a fresh launch.
        val delay = gate.recordFailure(nowMs = 0L, retryNotBeforeMs = 600_000L)
        assertEquals(600_000L, delay)
        assertFalse(gate.tryClaim(nowMs = 60_000L, isLaunch = false))
        assertFalse(gate.tryClaim(nowMs = 60_000L, isLaunch = true))
        assertFalse(gate.tryClaim(nowMs = 599_999L, isLaunch = true))
        assertTrue(gate.tryClaim(nowMs = 600_000L, isLaunch = false))
        gate.recordSuccess(nowMs = 600_000L)

        // A reset far in the future is not scheduled in-process; the next
        // foreground return or launch after the reset claims instead.
        val gate2 = AppUpdateAutoCheckGate()
        assertTrue(gate2.tryClaim(nowMs = 0L, isLaunch = true))
        assertNull(gate2.recordFailure(nowMs = 0L, retryNotBeforeMs = 3_600_000L))
        assertFalse(gate2.tryClaim(nowMs = 900_000L, isLaunch = true))
        assertTrue(gate2.tryClaim(nowMs = 3_600_000L, isLaunch = false))
    }

    @Test
    fun `released claim restores previous attempt timestamp`() {
        val gate = AppUpdateAutoCheckGate()
        assertTrue(gate.tryClaim(nowMs = 0L, isLaunch = true))
        // Automatic checks turned OFF: the claim is released unused.
        gate.releaseClaim()
        assertTrue(gate.tryClaim(nowMs = 1_000L, isLaunch = false))

        // After a failure, an aborted claim must not reset the backoff window.
        gate.recordFailure(nowMs = 1_000L)
        assertTrue(gate.tryClaim(nowMs = 11_000L, isLaunch = false))
        gate.releaseClaim()
        assertTrue(gate.tryClaim(nowMs = 11_001L, isLaunch = false))
    }

    @Test
    fun `release feed parser builds release from atom entry`() {
        val release = GitHubReleaseFeedParser.parseLatestRelease(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1/v1.2.3</id>
                <updated>2027-01-01T00:00:00Z</updated>
                <link rel="alternate" type="text/html"
                      href="https://github.com/Minashin1120/solis-android/releases/tag/v1.2.3"/>
                <title>Solis v1.2.3</title>
                <content type="html">&lt;h2&gt;v1.2.3&lt;/h2&gt;
                &lt;p&gt;summary &amp;amp; notes&lt;/p&gt;</content>
              </entry>
              <entry>
                <link rel="alternate" type="text/html"
                      href="https://github.com/Minashin1120/solis-android/releases/tag/v1.2.2"/>
                <title>Solis v1.2.2</title>
              </entry>
            </feed>
            """.trimIndent(),
        )

        assertEquals(AppVersion(1, 2, 3), release.version)
        assertEquals("solis-v1.2.3.apk", release.apkAsset.name)
        assertEquals(
            "https://github.com/Minashin1120/solis-android/releases/download/" +
                "v1.2.3/solis-v1.2.3.apk",
            release.apkAsset.downloadUrl,
        )
        assertEquals(
            "https://github.com/Minashin1120/solis-android/releases/download/" +
                "v1.2.3/SHA256SUMS.txt",
            release.checksumAsset.downloadUrl,
        )
        assertTrue(release.notes.contains("v1.2.3"))
        assertTrue(release.notes.contains("summary & notes"))
    }

    @Test
    fun `release feed parser rejects empty feed`() {
        assertUpdateFails {
            GitHubReleaseFeedParser.parseLatestRelease("<feed></feed>")
        }
    }

    @Test
    fun `update dialog announces each version only once on automatic check`() {
        val found = AppVersion(1, 0, 5)
        // Never announced: show.
        assertTrue(AppUpdateDialogPolicy.shouldShowOnAutoCheck(found, ""))
        assertTrue(AppUpdateDialogPolicy.shouldShowOnAutoCheck(found, "not-a-version"))
        // Same version already announced: stay silent.
        assertFalse(AppUpdateDialogPolicy.shouldShowOnAutoCheck(found, "1.0.5"))
        // A newer version than the announced one: show again.
        assertTrue(AppUpdateDialogPolicy.shouldShowOnAutoCheck(AppVersion(1, 0, 6), "1.0.5"))
        // Announced version is newer than the found one: stay silent.
        assertFalse(AppUpdateDialogPolicy.shouldShowOnAutoCheck(found, "1.0.6"))
    }

    private fun assertUpdateFails(block: () -> Unit) {
        try {
            block()
            fail("expected AppUpdateException")
        } catch (_: AppUpdateException) {
            // expected
        }
    }
}
