package com.solis.sns.data.update

import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateException
import com.solis.sns.domain.update.AppVersion
import com.solis.sns.domain.update.ReleaseAsset
import com.solis.sns.domain.update.Sha256Sums
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GitHubAppUpdateClientTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        tempDir = Files.createTempDirectory("solis-update-client-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `fetch latest release parses github response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "tag_name": "v9.8.7",
                      "name": "Solis v9.8.7",
                      "body": "release notes",
                      "html_url": "${server.url("/releases/v9.8.7")}",
                      "published_at": "2027-01-01T00:00:00Z",
                      "assets": [
                        {
                          "name": "solis-v9.8.7.apk",
                          "browser_download_url": "${server.url("/solis-v9.8.7.apk")}",
                          "size": 3
                        },
                        {
                          "name": "SHA256SUMS.txt",
                          "browser_download_url": "${server.url("/SHA256SUMS.txt")}",
                          "size": 84
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val release = client().fetchLatestRelease()

        assertEquals(AppVersion(9, 8, 7), release.version)
        assertEquals("solis-v9.8.7.apk", release.apkAsset.name)
        val request = server.takeRequest()
        assertEquals("/repos/Minashin1120/solis-android/releases/latest", request.path)
        assertTrue(request.getHeader("User-Agent")!!.contains("Solis/1.0.1"))
    }

    @Test
    fun `fetch release history parses list response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "tag_name": "v9.8.7",
                        "name": "Solis v9.8.7",
                        "body": "latest notes",
                        "html_url": "${server.url("/releases/v9.8.7")}",
                        "published_at": "2027-01-02T00:00:00Z",
                        "draft": false,
                        "prerelease": false
                      },
                      {
                        "tag_name": "v9.8.6",
                        "name": "Solis v9.8.6",
                        "body": "older notes",
                        "html_url": "${server.url("/releases/v9.8.6")}",
                        "published_at": "2027-01-01T00:00:00Z",
                        "draft": false,
                        "prerelease": false
                      }
                    ]
                    """.trimIndent(),
                ),
        )

        val entries = client().fetchReleaseHistory()

        assertEquals(listOf("v9.8.7", "v9.8.6"), entries.map { it.tagName })
        assertEquals("latest notes", entries[0].notes)
        val request = server.takeRequest()
        assertEquals(
            "/repos/Minashin1120/solis-android/releases?per_page=20",
            request.path,
        )
    }

    @Test
    fun `fetch latest release revalidates with etag`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"release-etag\"")
                .setBody(latestReleaseBody()),
        )
        server.enqueue(MockResponse().setResponseCode(304))

        val client = client()
        assertEquals(AppVersion(9, 8, 7), client.fetchLatestRelease().version)
        // 304: the cached body is reused instead of failing or re-parsing
        // an empty response.
        assertEquals(AppVersion(9, 8, 7), client.fetchLatestRelease().version)

        server.takeRequest()
        val revalidation = server.takeRequest()
        assertEquals("\"release-etag\"", revalidation.getHeader("If-None-Match"))
    }

    @Test
    fun `fetch latest release falls back to atom feed when rate limited`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setHeader("X-RateLimit-Remaining", "0")
                .setHeader("X-RateLimit-Reset", "1893456000")
                .setBody("""{"message":"API rate limit exceeded"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/atom+xml")
                .setBody(
                    """
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <entry>
                        <updated>2027-01-01T00:00:00Z</updated>
                        <link rel="alternate" type="text/html"
                              href="${server.url("/releases/tag/v9.8.7")}"/>
                        <title>Solis v9.8.7</title>
                        <content type="html">&lt;p&gt;feed notes&lt;/p&gt;</content>
                      </entry>
                    </feed>
                    """.trimIndent(),
                ),
        )

        val release = client().fetchLatestRelease()

        assertEquals(AppVersion(9, 8, 7), release.version)
        assertEquals("feed notes", release.notes)
        assertEquals(
            server.url("/releases/download/v9.8.7/solis-v9.8.7.apk").toString(),
            release.apkAsset.downloadUrl,
        )
        assertEquals(
            server.url("/releases/download/v9.8.7/SHA256SUMS.txt").toString(),
            release.checksumAsset.downloadUrl,
        )
        server.takeRequest()
        assertEquals("/releases.atom", server.takeRequest().path)
    }

    @Test
    fun `rate limit error carries reset time when feed also fails`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("X-RateLimit-Remaining", "0")
                .setHeader("X-RateLimit-Reset", "1893456000")
                .setBody("{}"),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        try {
            client().fetchLatestRelease()
            fail("expected AppUpdateException")
        } catch (error: AppUpdateException) {
            assertEquals(429, error.httpCode)
            assertTrue(error.isRateLimited)
            assertEquals(1893456000_000L, error.retryNotBeforeEpochMs)
        }
    }

    @Test
    fun `download verifies checksum and returns apk`() = runBlocking {
        val apkBytes = "fake-apk".toByteArray()
        val hash = Sha256Sums.sha256Hex(apkBytes.inputStream())
        server.enqueue(MockResponse().setResponseCode(200).setBody("$hash  solis-v9.8.7.apk\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(apkBytes)))

        var lastProgress = 0L
        val file = client().downloadAndVerify(release(apkBytes.size.toLong()), tempDir) { downloaded, _ ->
            lastProgress = downloaded
        }

        assertEquals("solis-v9.8.7.apk", file.name)
        assertTrue(file.readBytes().contentEquals(apkBytes))
        assertEquals(apkBytes.size.toLong(), lastProgress)
        assertFalse(File(tempDir, "solis-v9.8.7.apk.part").exists())
    }

    @Test
    fun `download deletes partial file on checksum mismatch`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("${"0".repeat(64)}  solis-v9.8.7.apk\n"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("fake-apk"))

        try {
            client().downloadAndVerify(release(sizeBytes = 8), tempDir)
            fail("expected AppUpdateException")
        } catch (_: AppUpdateException) {
            // expected
        }

        assertFalse(File(tempDir, "solis-v9.8.7.apk").exists())
        assertFalse(File(tempDir, "solis-v9.8.7.apk.part").exists())
    }

    private fun client(): GitHubAppUpdateClient = GitHubAppUpdateClient(
        httpClient = OkHttpClient(),
        currentVersionName = "1.0.1",
        latestReleaseUrl = server.url("/repos/Minashin1120/solis-android/releases/latest").toString(),
        releaseHistoryUrl = server.url("/repos/Minashin1120/solis-android/releases").toString(),
        releaseFeedUrl = server.url("/releases.atom").toString(),
        requireHttps = false,
        allowedHosts = null,
    )

    private fun latestReleaseBody(): String =
        """
        {
          "tag_name": "v9.8.7",
          "name": "Solis v9.8.7",
          "body": "release notes",
          "html_url": "${server.url("/releases/v9.8.7")}",
          "published_at": "2027-01-01T00:00:00Z",
          "assets": [
            {
              "name": "solis-v9.8.7.apk",
              "browser_download_url": "${server.url("/solis-v9.8.7.apk")}",
              "size": 3
            },
            {
              "name": "SHA256SUMS.txt",
              "browser_download_url": "${server.url("/SHA256SUMS.txt")}",
              "size": 84
            }
          ]
        }
        """.trimIndent()

    private fun release(sizeBytes: Long): AppRelease = AppRelease(
        version = AppVersion(9, 8, 7),
        tagName = "v9.8.7",
        name = "Solis v9.8.7",
        notes = "",
        htmlUrl = server.url("/releases/v9.8.7").toString(),
        publishedAt = null,
        apkAsset = ReleaseAsset(
            name = "solis-v9.8.7.apk",
            downloadUrl = server.url("/solis-v9.8.7.apk").toString(),
            sizeBytes = sizeBytes,
        ),
        checksumAsset = ReleaseAsset(
            name = "SHA256SUMS.txt",
            downloadUrl = server.url("/SHA256SUMS.txt").toString(),
            sizeBytes = 84,
        ),
    )
}
