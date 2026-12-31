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
    fun `automatic update check gate allows once per process instance`() {
        val gate = AppUpdateAutoCheckGate()

        assertTrue(gate.tryClaim())
        assertFalse(gate.tryClaim())
        assertFalse(gate.tryClaim())

        // A new process gets a new gate, so the next cold start can check again.
        assertTrue(AppUpdateAutoCheckGate().tryClaim())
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
