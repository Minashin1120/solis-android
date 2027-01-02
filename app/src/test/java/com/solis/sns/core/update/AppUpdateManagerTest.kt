package com.solis.sns.core.update

import com.solis.sns.core.time.FakeClock
import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateAutoCheckGate
import com.solis.sns.domain.update.AppUpdateException
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.domain.update.AppVersion
import com.solis.sns.domain.update.ReleaseAsset
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateManagerTest {

    @Test
    fun `launch check finds update and announces dialog once`() = runTest {
        val clock = FakeClock(1_000L)
        var lastNotified = ""
        val release = sampleRelease("1.0.2")
        val manager = AppUpdateManager(
            currentVersionName = "1.0.1",
            clock = clock,
            fetchLatestRelease = { release },
            fetchReleaseHistory = { emptyList() },
            downloadAndVerify = { _, _, _ -> File("unused.apk") },
            updateDirectoryProvider = { File(".") },
            isAutoCheckEnabled = { true },
            getLastNotifiedVersion = { lastNotified },
            setLastNotifiedVersion = { lastNotified = it },
            scope = backgroundScope,
        )

        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()

        assertEquals(AppUpdateUiState.Available(release), manager.state.value)
        assertTrue(manager.dialogVisible.value)

        // Dialog composed -> version recorded; dismissing and re-checking does not re-open it.
        manager.markDialogShown(release)
        runCurrent()
        assertEquals("1.0.2", lastNotified)
        manager.dismissDialog()
        assertFalse(manager.dialogVisible.value)

        clock.advanceMs(AppUpdateAutoCheckGate.LAUNCH_INTERVAL_MS)
        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(AppUpdateUiState.Available(release), manager.state.value)
        assertFalse(manager.dialogVisible.value)
    }

    @Test
    fun `warm launch rechecks after launch interval and keeps state while throttled`() = runTest {
        val clock = FakeClock(1_000L)
        var remoteRelease = sampleRelease("1.0.1")
        var fetchCount = 0
        val manager = AppUpdateManager(
            currentVersionName = "1.0.1",
            clock = clock,
            fetchLatestRelease = {
                fetchCount += 1
                remoteRelease
            },
            fetchReleaseHistory = { emptyList() },
            downloadAndVerify = { _, _, _ -> File("unused.apk") },
            updateDirectoryProvider = { File(".") },
            isAutoCheckEnabled = { true },
            getLastNotifiedVersion = { "" },
            setLastNotifiedVersion = { },
            scope = backgroundScope,
        )

        // Initial launch finds up-to-date.
        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(1, fetchCount)
        assertTrue(manager.state.value is AppUpdateUiState.UpToDate)

        // New release published; warm launch within launch interval keeps previous state.
        remoteRelease = sampleRelease("1.0.2")
        clock.advanceMs(AppUpdateAutoCheckGate.LAUNCH_INTERVAL_MS - 1)
        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(1, fetchCount)
        assertTrue(manager.state.value is AppUpdateUiState.UpToDate)

        // Once launch interval passes, warm launch fetches the new release.
        clock.advanceMs(1)
        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(2, fetchCount)
        assertEquals(AppUpdateUiState.Available(remoteRelease), manager.state.value)
        assertTrue(manager.dialogVisible.value)
    }

    @Test
    fun `transient startup failure retries automatically after short backoff`() = runTest {
        val clock = FakeClock(1_000L)
        val release = sampleRelease("1.0.2")
        var attempts = 0
        val manager = AppUpdateManager(
            currentVersionName = "1.0.1",
            clock = clock,
            fetchLatestRelease = {
                attempts += 1
                if (attempts == 1) {
                    throw AppUpdateException("network not ready")
                }
                release
            },
            fetchReleaseHistory = { emptyList() },
            downloadAndVerify = { _, _, _ -> File("unused.apk") },
            updateDirectoryProvider = { File(".") },
            isAutoCheckEnabled = { true },
            getLastNotifiedVersion = { "" },
            setLastNotifiedVersion = { },
            scope = backgroundScope,
        )

        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(AppUpdateUiState.Idle, manager.state.value)

        // Advance past the 10s first retry backoff.
        clock.advanceMs(10_000L)
        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals(2, attempts)
        assertEquals(AppUpdateUiState.Available(release), manager.state.value)
        assertTrue(manager.dialogVisible.value)
    }

    @Test
    fun `re-enabling automatic checks runs immediately`() = runTest {
        val clock = FakeClock(1_000L)
        var autoCheckEnabled = false
        val release = sampleRelease("1.0.2")
        val manager = AppUpdateManager(
            currentVersionName = "1.0.1",
            clock = clock,
            fetchLatestRelease = { release },
            fetchReleaseHistory = { emptyList() },
            downloadAndVerify = { _, _, _ -> File("unused.apk") },
            updateDirectoryProvider = { File(".") },
            isAutoCheckEnabled = { autoCheckEnabled },
            getLastNotifiedVersion = { "" },
            setLastNotifiedVersion = { },
            scope = backgroundScope,
        )

        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(AppUpdateUiState.Idle, manager.state.value)

        autoCheckEnabled = true
        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(AppUpdateUiState.Available(release), manager.state.value)
    }

    @Test
    fun `manual check is blocked while another check is in progress`() = runTest {
        val clock = FakeClock(1_000L)
        var calls = 0
        val gate = kotlinx.coroutines.CompletableDeferred<AppRelease>()
        val manager = AppUpdateManager(
            currentVersionName = "1.0.1",
            clock = clock,
            fetchLatestRelease = {
                calls++
                gate.await()
            },
            fetchReleaseHistory = { emptyList() },
            downloadAndVerify = { _, _, _ -> File("unused.apk") },
            updateDirectoryProvider = { File(".") },
            isAutoCheckEnabled = { true },
            getLastNotifiedVersion = { "" },
            setLastNotifiedVersion = { },
            scope = backgroundScope,
        )

        manager.maybeAutoCheck(isLaunch = true)
        runCurrent()
        assertEquals(AppUpdateUiState.Checking, manager.state.value)
        assertEquals(1, calls)

        // Manual check while already checking must be blocked.
        manager.checkForUpdate(manual = true)
        runCurrent()
        assertEquals(1, calls)

        gate.complete(sampleRelease("1.0.2"))
        runCurrent()
        assertEquals(AppUpdateUiState.Available(sampleRelease("1.0.2")), manager.state.value)
    }

    private fun sampleRelease(version: String): AppRelease {
        val parsed = AppVersion.parse(version)!!
        return AppRelease(
            version = parsed,
            tagName = "v$parsed",
            name = "Solis v$parsed",
            notes = "notes",
            htmlUrl = "https://github.com/Minashin1120/solis-android/releases/tag/v$parsed",
            publishedAt = "2027-01-02T00:00:00Z",
            apkAsset = ReleaseAsset(
                name = "solis-v$parsed.apk",
                downloadUrl = "https://github.com/Minashin1120/solis-android/releases/download/v$parsed/solis-v$parsed.apk",
                sizeBytes = 1024L,
            ),
            checksumAsset = ReleaseAsset(
                name = "SHA256SUMS.txt",
                downloadUrl = "https://github.com/Minashin1120/solis-android/releases/download/v$parsed/SHA256SUMS.txt",
                sizeBytes = 64L,
            ),
        )
    }
}
