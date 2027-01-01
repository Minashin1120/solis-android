package com.solis.sns.core.update

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateInstallerTest {

    @Test
    fun `session install starts at android 12`() {
        // API 31 is where setRequireUserAction / the no-user-action update
        // conditions exist; below it the legacy installer intent is used.
        assertEquals(31, AppUpdateInstaller.SESSION_INSTALL_MIN_SDK)
    }

    @Test
    fun `install failure messages name the reason`() {
        assertTrue(
            AppUpdateInstaller.installFailureMessage(
                PackageInstaller.STATUS_FAILURE_STORAGE,
                null,
            ).contains("空き容量"),
        )
        assertTrue(
            AppUpdateInstaller.installFailureMessage(
                PackageInstaller.STATUS_FAILURE_CONFLICT,
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
            ).contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"),
        )
        assertEquals(
            "インストールに失敗しました",
            AppUpdateInstaller.installFailureMessage(
                PackageInstaller.STATUS_FAILURE,
                "",
            ),
        )
    }
}
