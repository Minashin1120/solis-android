package com.solis.sns.domain.update

/**
 * Decides when an automatic (non-manual) update check may run.
 *
 * Previously this was a one-shot process gate: the first ViewModel claimed
 * the only automatic check for the whole process, failures were swallowed,
 * and returning from the background never checked again. Because Android
 * keeps the process alive for days, a single transient failure at cold
 * start (network not ready yet, GitHub rate limit, release assets still
 * uploading) or simply backgrounding the app meant updates were often
 * never fetched until the process happened to die.
 *
 * Now:
 * - the first check in a process always runs (cold start),
 * - a later foreground return re-checks once [SUCCESS_INTERVAL_MS] has
 *   passed since the last successful check,
 * - after a failure, a foreground return (or the scheduled in-process
 *   retry) may re-check after a bounded exponential backoff, honouring a
 *   server-provided retry time (GitHub rate-limit reset) when present,
 * - only one automatic check is in flight at a time.
 *
 * A fresh instance is created for tests; production uses [processGate].
 */
class AppUpdateAutoCheckGate {
    private var inFlight = false
    private var lastAttemptMs: Long? = null
    private var lastSuccessMs: Long? = null
    private var consecutiveFailures = 0
    private var retryNotBeforeMs: Long? = null

    /** Claims an automatic check at [nowMs]; false when throttled/in flight. */
    @Synchronized
    fun tryClaim(nowMs: Long): Boolean {
        if (inFlight) return false
        val lastAttempt = lastAttemptMs
        if (lastAttempt != null) {
            val lastSuccess = lastSuccessMs
            val due = when {
                retryNotBeforeMs != null && nowMs < retryNotBeforeMs!! -> false
                consecutiveFailures > 0 ->
                    nowMs - lastAttempt >= failureBackoffMs(consecutiveFailures)
                lastSuccess != null -> nowMs - lastSuccess >= SUCCESS_INTERVAL_MS
                else -> true
            }
            if (!due) return false
        }
        inFlight = true
        lastAttemptMs = nowMs
        return true
    }

    @Synchronized
    fun recordSuccess(nowMs: Long) {
        inFlight = false
        lastSuccessMs = nowMs
        consecutiveFailures = 0
        retryNotBeforeMs = null
    }

    /**
     * Records a failed check. [retryNotBeforeMs] is the server-provided
     * earliest retry time (e.g. GitHub `X-RateLimit-Reset`), if any.
     * Returns the delay after which an in-process retry may run, or null
     * when the automatic retry budget for this failure streak is used up
     * (a later foreground return can still claim a check after backoff).
     */
    @Synchronized
    fun recordFailure(nowMs: Long, retryNotBeforeMs: Long? = null): Long? {
        inFlight = false
        consecutiveFailures += 1
        this.retryNotBeforeMs = retryNotBeforeMs
        if (consecutiveFailures > MAX_AUTOMATIC_RETRIES) return null
        val backoff = failureBackoffMs(consecutiveFailures)
        val serverDelay = retryNotBeforeMs?.let { (it - nowMs).coerceAtLeast(0L) } ?: 0L
        // Do not schedule an in-process retry absurdly far out for a rate
        // limit reset; the next foreground return after the reset retries.
        val delay = maxOf(backoff, serverDelay)
        return delay.takeIf { it <= MAX_SCHEDULED_RETRY_DELAY_MS }
    }

    /** Releases a claim without recording an outcome (e.g. setting is OFF). */
    @Synchronized
    fun releaseClaim() {
        inFlight = false
        // The claim never became a check, so it must not throttle the next
        // foreground return if the user turns automatic checks back on.
        if (lastSuccessMs == null && consecutiveFailures == 0) {
            lastAttemptMs = null
        }
    }

    companion object {
        val processGate = AppUpdateAutoCheckGate()

        /** Foreground returns re-check at most this often after a success. */
        const val SUCCESS_INTERVAL_MS = 60L * 60L * 1000L

        /** In-process retries after a failed automatic check. */
        const val MAX_AUTOMATIC_RETRIES = 3

        const val MAX_SCHEDULED_RETRY_DELAY_MS = 15L * 60L * 1000L

        private const val FAILURE_BACKOFF_BASE_MS = 60L * 1000L
        private const val FAILURE_BACKOFF_MAX_MS = 15L * 60L * 1000L

        fun failureBackoffMs(consecutiveFailures: Int): Long {
            if (consecutiveFailures <= 0) return 0L
            val shift = (consecutiveFailures - 1).coerceAtMost(10)
            return (FAILURE_BACKOFF_BASE_MS shl shift)
                .coerceAtMost(FAILURE_BACKOFF_MAX_MS)
        }
    }
}

/**
 * Decides whether the automatic check may announce a found update with a
 * dialog. The same version is announced only once: after it has been shown,
 * later cold starts stay silent (the settings badge/section still show it)
 * until a newer version appears.
 */
object AppUpdateDialogPolicy {
    fun shouldShowOnAutoCheck(foundVersion: AppVersion, lastNotifiedVersion: String): Boolean {
        val lastNotified = AppVersion.parse(lastNotifiedVersion) ?: return true
        return foundVersion > lastNotified
    }
}
