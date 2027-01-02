package com.solis.sns.domain.update

/**
 * Decides when an automatic (non-manual) update check may run.
 *
 * The gate lives inside the process-scoped AppUpdateManager (held by
 * SolisAppContainer), so check results and throttling stay aligned even when
 * MainActivity / SolisViewModel is destroyed and recreated while the process
 * stays alive.
 *
 * Policy:
 * - the first check in a process always runs (cold start),
 * - a fresh Activity launch (`isLaunch = true`, e.g. warm start after the
 *   Activity was destroyed) re-checks once [LAUNCH_INTERVAL_MS] has passed
 *   since the last success, and immediately retries past non-rate-limit
 *   failures instead of making the user wait for an old backoff,
 * - a foreground return (`isLaunch = false`, including Android 12+ where Back
 *   moves the task to the background instead of finishing the Activity)
 *   re-checks once [SUCCESS_INTERVAL_MS] has passed since the last success,
 * - after a failure, a foreground return or scheduled in-process retry may
 *   re-check after a bounded exponential backoff (starting short so startup
 *   network readiness blips recover quickly), always honouring a
 *   server-provided retry time (GitHub `Retry-After` / `X-RateLimit-Reset`),
 * - only one automatic check is in flight at a time.
 */
class AppUpdateAutoCheckGate {
    private var inFlight = false
    private var lastAttemptMs: Long? = null
    private var previousLastAttemptMs: Long? = null
    private var lastSuccessMs: Long? = null
    private var consecutiveFailures = 0
    private var retryNotBeforeMs: Long? = null

    /**
     * Claims an automatic check at [nowMs]; returns false when throttled or
     * already in flight. Pass [isLaunch] = true for a fresh Activity launch
     * (`savedInstanceState == null`) or when the user just re-enabled
     * automatic checks.
     */
    @Synchronized
    fun tryClaim(nowMs: Long, isLaunch: Boolean = false): Boolean {
        if (inFlight) return false
        if (retryNotBeforeMs != null && nowMs < retryNotBeforeMs!!) return false

        val lastAttempt = lastAttemptMs
        if (lastAttempt != null) {
            val lastSuccess = lastSuccessMs
            val due = when {
                consecutiveFailures > 0 ->
                    isLaunch || nowMs - lastAttempt >= failureBackoffMs(consecutiveFailures)
                lastSuccess != null -> {
                    val interval = if (isLaunch) LAUNCH_INTERVAL_MS else SUCCESS_INTERVAL_MS
                    nowMs - lastSuccess >= interval
                }
                else -> true
            }
            if (!due) return false
        }
        inFlight = true
        previousLastAttemptMs = lastAttemptMs
        lastAttemptMs = nowMs
        return true
    }

    @Synchronized
    fun recordSuccess(nowMs: Long) {
        inFlight = false
        previousLastAttemptMs = null
        lastSuccessMs = nowMs
        consecutiveFailures = 0
        retryNotBeforeMs = null
    }

    /**
     * Records a failed check. [retryNotBeforeMs] is the server-provided
     * earliest retry time (e.g. GitHub `X-RateLimit-Reset`), if any.
     * Returns the delay after which an in-process retry may run, or null
     * when the automatic retry budget for this failure streak is used up
     * (a later foreground return or launch can still claim a check).
     */
    @Synchronized
    fun recordFailure(nowMs: Long, retryNotBeforeMs: Long? = null): Long? {
        inFlight = false
        previousLastAttemptMs = null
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

    /** Releases a claim without recording an outcome (e.g. setting is OFF or cancelled). */
    @Synchronized
    fun releaseClaim() {
        inFlight = false
        // Restore the pre-claim attempt timestamp so an aborted claim never
        // extends an existing backoff or throttles the next check.
        lastAttemptMs = previousLastAttemptMs
        previousLastAttemptMs = null
    }

    companion object {
        /** Warm-start launches re-check at most this often after a success. */
        const val LAUNCH_INTERVAL_MS = 60L * 1000L

        /** Foreground returns re-check at most this often after a success. */
        const val SUCCESS_INTERVAL_MS = 5L * 60L * 1000L

        /** In-process retries after a failed automatic check. */
        const val MAX_AUTOMATIC_RETRIES = 3

        const val MAX_SCHEDULED_RETRY_DELAY_MS = 15L * 60L * 1000L

        private const val FAILURE_BACKOFF_BASE_MS = 10L * 1000L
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
 * later launches stay silent (the settings badge/section still show it)
 * until a newer version appears.
 */
object AppUpdateDialogPolicy {
    fun shouldShowOnAutoCheck(foundVersion: AppVersion, lastNotifiedVersion: String): Boolean {
        val lastNotified = AppVersion.parse(lastNotifiedVersion) ?: return true
        return foundVersion > lastNotified
    }
}
