package com.colabworkspace.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Duration
import java.time.Instant

enum class SessionStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    RUNNING,
    OFFLINE,
    RECONNECTING,
    UNKNOWN,
    TERMINATED,
    AUTH_REQUIRED,
    ERROR,
    STOPPED,
}

enum class StatusSource {
    NAVIGATION,
    NETWORK,
    RENDERER,
    USER,
    RESTORE,
    AUTH_ORIGIN,
    COOPERATIVE_CHECKPOINT,
}

data class Observation(
    val status: SessionStatus,
    val source: StatusSource,
    val observedAt: Instant,
    val detail: String? = null,
)

data class Freshness(
    val isStale: Boolean,
    val lastVerifiedAt: Instant?,
    val age: Duration?,
)

data class SessionSnapshot(
    val browser: Observation,
    val runtime: Observation,
    val job: Observation,
    val lastUrl: String? = null,
    val lastVerifiedAt: Instant? = null,
    val lastVerifiedStatus: SessionStatus? = null,
)

/**
 * Explicit state model with three independent layers:
 *
 *  - browser: what the embedded engine has actually observed
 *  - runtime: the hosted Colab VM, which this app cannot verify in Phase 1
 *  - job: cell execution, which this app cannot verify without a supported signal
 *
 * A page load never proves that a runtime is alive or that a cell is running.
 * The runtime/job layers intentionally stay UNKNOWN unless a cooperative,
 * documented signal is added in a later phase.
 */
class SessionStateMachine(
    private val clock: Clock = Clock.systemUTC(),
    private val staleAfter: Duration = Duration.ofMinutes(5),
) {
    private val lock = Any()
    private var lastUrl: String? = null
    private var lastVerifiedAt: Instant? = null
    private var lastVerifiedStatus: SessionStatus? = null

    private val initial = now()
    private val _snapshot = MutableStateFlow(
        SessionSnapshot(
            browser = Observation(
                status = SessionStatus.UNKNOWN,
                source = StatusSource.RESTORE,
                observedAt = initial,
                detail = "No fresh browser observation. Open the notebook to verify.",
            ),
            runtime = unknownRuntime("No supported runtime observation exists."),
            job = unknownJob("No supported job observation exists."),
        )
    )
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    fun current(): SessionSnapshot = _snapshot.value

    fun recordLocation(url: String?) {
        synchronized(lock) {
            if (url != null) lastUrl = url
            val host = url?.let { com.colabworkspace.util.Urls.originOf(it) }
            if (host == AUTH_ORIGIN) {
                setBrowserLocked(
                    SessionStatus.AUTH_REQUIRED,
                    StatusSource.AUTH_ORIGIN,
                    "A Google sign-in page is open. Sign-in has not been verified.",
                    verify = false,
                )
            } else if (host == GOOGLE_UNSUPPORTED_BROWSER_HELP_ORIGIN &&
                url?.let { com.colabworkspace.util.Urls.pathOf(it) }?.contains("7675428") == true
            ) {
                setBrowserLocked(
                    SessionStatus.AUTH_REQUIRED,
                    StatusSource.AUTH_ORIGIN,
                    "Google's unsupported-browser help page was reached. Record this as a possible sign-in block.",
                    verify = false,
                )
            } else {
                publishLocked()
            }
        }
    }

    fun onPageStart(url: String?) {
        synchronized(lock) {
            if (url != null) lastUrl = url
            setBrowserLocked(
                SessionStatus.CONNECTING,
                StatusSource.NAVIGATION,
                "Page load started. No runtime or job conclusion is drawn.",
                verify = false,
            )
        }
    }

    fun onPageStop(success: Boolean) {
        synchronized(lock) {
            val host = lastUrl?.let { com.colabworkspace.util.Urls.originOf(it) }
            when {
                success && host == null -> setBrowserLocked(
                    SessionStatus.UNKNOWN, StatusSource.NAVIGATION,
                    "Waiting for a web page.", verify = false,
                )
                host == AUTH_ORIGIN -> setBrowserLocked(
                    SessionStatus.AUTH_REQUIRED,
                    StatusSource.AUTH_ORIGIN,
                    "A Google sign-in page is open. Sign-in has not been verified.",
                    verify = true,
                )
                host == GOOGLE_UNSUPPORTED_BROWSER_HELP_ORIGIN -> setBrowserLocked(
                    SessionStatus.AUTH_REQUIRED,
                    StatusSource.AUTH_ORIGIN,
                    "Google's unsupported-browser help page was reached. Record this as a possible sign-in block.",
                    verify = true,
                )
                success -> setBrowserLocked(
                    SessionStatus.CONNECTED,
                    StatusSource.NAVIGATION,
                    "Page reported load complete. Runtime and job remain unverified.",
                    verify = true,
                )
                _snapshot.value.browser.status == SessionStatus.OFFLINE -> setBrowserLocked(
                    SessionStatus.OFFLINE,
                    StatusSource.NETWORK,
                    "Page failed while the device reports no validated network.",
                    verify = false,
                )
                else -> setBrowserLocked(
                    SessionStatus.ERROR,
                    StatusSource.NAVIGATION,
                    "Page load failed. TLS errors are never bypassed.",
                    verify = true,
                )
            }
        }
    }

    fun onNetworkLost() {
        synchronized(lock) {
            if (_snapshot.value.browser.status == SessionStatus.STOPPED) return
            setBrowserLocked(
                SessionStatus.OFFLINE,
                StatusSource.NETWORK,
                "No validated network. The session is preserved; no reload was triggered.",
                verify = false,
            )
        }
    }

    fun onNetworkRestored() {
        synchronized(lock) {
            if (_snapshot.value.browser.status != SessionStatus.OFFLINE) return
            setBrowserLocked(
                SessionStatus.RECONNECTING,
                StatusSource.NETWORK,
                "Validated network restored. Native reconnect is allowed; no reload was triggered.",
                verify = false,
            )
        }
    }

    fun onRendererCrash(kind: String) {
        synchronized(lock) {
            setBrowserLocked(
                SessionStatus.ERROR,
                StatusSource.RENDERER,
                "Renderer $kind. The page must be reloaded by the user before any further action.",
                verify = true,
            )
        }
    }

    fun onUserStop() {
        synchronized(lock) {
            setBrowserLocked(
                SessionStatus.STOPPED,
                StatusSource.USER,
                "User stopped monitoring. Remote runtime was not terminated.",
                verify = true,
            )
        }
    }

    fun onProcessRestored(restoredUrl: String?, previouslyVerifiedAt: Instant?) {
        synchronized(lock) {
            lastUrl = restoredUrl
            lastVerifiedAt = previouslyVerifiedAt
            lastVerifiedStatus = null
            setBrowserLocked(
                SessionStatus.UNKNOWN,
                StatusSource.RESTORE,
                "Process restarted. Restore metadata only; fresh observation is required.",
                verify = false,
            )
        }
    }

    fun observeJob(status: SessionStatus, source: StatusSource, detail: String? = null) {
        if (source != StatusSource.COOPERATIVE_CHECKPOINT && source != StatusSource.USER) return
        synchronized(lock) {
            val at = now()
            publishLocked(job = Observation(status, source, at, detail))
        }
    }

    fun observeRuntime(status: SessionStatus, source: StatusSource, detail: String? = null) {
        if (source != StatusSource.COOPERATIVE_CHECKPOINT && source != StatusSource.USER) return
        synchronized(lock) {
            val at = now()
            publishLocked(runtime = Observation(status, source, at, detail))
        }
    }

    fun freshness(at: Instant = now()): Freshness {
        val verified = synchronized(lock) { lastVerifiedAt }
            ?: return Freshness(false, null, null)
        val age = Duration.between(verified, at)
        return Freshness(age > staleAfter, verified, age)
    }

    private fun setBrowserLocked(
        status: SessionStatus,
        source: StatusSource,
        detail: String?,
        verify: Boolean,
    ) {
        val at = now()
        if (verify) {
            lastVerifiedAt = at
            lastVerifiedStatus = status
        }
        publishLocked(
            browser = Observation(status, source, at, detail),
            includeVerified = true,
        )
    }

    private fun publishLocked(
        browser: Observation? = null,
        runtime: Observation? = null,
        job: Observation? = null,
        includeVerified: Boolean = true,
    ) {
        val existing = _snapshot.value
        _snapshot.value = existing.copy(
            browser = browser ?: existing.browser,
            runtime = runtime ?: existing.runtime,
            job = job ?: existing.job,
            lastUrl = lastUrl,
            lastVerifiedAt = if (includeVerified) lastVerifiedAt else existing.lastVerifiedAt,
            lastVerifiedStatus = if (includeVerified) lastVerifiedStatus else existing.lastVerifiedStatus,
        )
    }

    private fun unknownRuntime(detail: String): Observation =
        Observation(SessionStatus.UNKNOWN, StatusSource.RESTORE, now(), detail)

    private fun unknownJob(detail: String): Observation =
        Observation(SessionStatus.UNKNOWN, StatusSource.RESTORE, now(), detail)

    private fun now(): Instant = clock.instant()

    private companion object {
        const val AUTH_ORIGIN = "https://accounts.google.com"
        const val GOOGLE_UNSUPPORTED_BROWSER_HELP_ORIGIN = "https://support.google.com"
    }
}
