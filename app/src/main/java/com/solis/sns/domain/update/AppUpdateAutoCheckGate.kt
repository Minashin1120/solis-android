package com.solis.sns.domain.update

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Allows one automatic update check per app process. A fresh instance is
 * created for tests; production uses [processGate], whose lifetime is the
 * process lifetime, so returning from the background (resume) cannot claim
 * another automatic check.
 */
class AppUpdateAutoCheckGate {
    private val claimed = AtomicBoolean(false)

    fun tryClaim(): Boolean = claimed.compareAndSet(false, true)

    companion object {
        val processGate = AppUpdateAutoCheckGate()
    }
}
