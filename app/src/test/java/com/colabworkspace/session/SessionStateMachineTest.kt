package com.colabworkspace.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class SessionStateMachineTest {

    private class MutableClock(private var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = current

        fun advance(duration: Duration) {
            current = current.plus(duration)
        }
    }

    private val start = Instant.parse("2026-12-16T10:00:00Z")
    private val clock = MutableClock(start)
    private val machine = SessionStateMachine(clock = clock, staleAfter = Duration.ofMinutes(5))

    @Test
    fun `initial state is unknown and claims nothing`() {
        val snapshot = machine.current()
        assertEquals(SessionStatus.UNKNOWN, snapshot.browser.status)
        assertEquals(SessionStatus.UNKNOWN, snapshot.runtime.status)
        assertEquals(SessionStatus.UNKNOWN, snapshot.job.status)
        assertEquals(null, snapshot.lastVerifiedAt)
    }

    @Test
    fun `page load marks browser only`() {
        machine.onPageStart("https://colab.research.google.com/drive/abc")
        assertEquals(SessionStatus.CONNECTING, machine.current().browser.status)

        machine.onPageStop(true)
        val snapshot = machine.current()
        assertEquals(SessionStatus.CONNECTED, snapshot.browser.status)
        assertEquals(StatusSource.NAVIGATION, snapshot.browser.source)
        assertEquals(SessionStatus.UNKNOWN, snapshot.runtime.status)
        assertEquals(SessionStatus.UNKNOWN, snapshot.job.status)
        assertNotNull(snapshot.lastVerifiedAt)
    }

    @Test
    fun `sign in origin is auth required and not treated as connected`() {
        machine.onPageStart("https://accounts.google.com/v3/signin/identifier")
        machine.onPageStop(true)
        val snapshot = machine.current()
        assertEquals(SessionStatus.AUTH_REQUIRED, snapshot.browser.status)
        assertEquals(StatusSource.AUTH_ORIGIN, snapshot.browser.source)
    }

    @Test
    fun `unsupported browser help page is recorded as a possible block`() {
        machine.onPageStart("https://support.google.com/accounts/answer/7675428?hl=en")
        machine.onPageStop(true)
        assertEquals(SessionStatus.AUTH_REQUIRED, machine.current().browser.status)
    }

    @Test
    fun `network loss is offline and restore is reconnecting`() {
        machine.onNetworkLost()
        assertEquals(SessionStatus.OFFLINE, machine.current().browser.status)

        machine.onNetworkRestored()
        assertEquals(SessionStatus.RECONNECTING, machine.current().browser.status)
    }

    @Test
    fun `failed page while offline stays offline`() {
        machine.onNetworkLost()
        machine.onPageStop(false)
        assertEquals(SessionStatus.OFFLINE, machine.current().browser.status)
    }

    @Test
    fun `renderer crash is an error that requires a user reload`() {
        machine.onRendererCrash("killed")
        val snapshot = machine.current()
        assertEquals(SessionStatus.ERROR, snapshot.browser.status)
        assertEquals(StatusSource.RENDERER, snapshot.browser.source)
    }

    @Test
    fun `user stop does not claim the remote runtime stopped`() {
        machine.onUserStop()
        assertEquals(SessionStatus.STOPPED, machine.current().browser.status)
        assertEquals(SessionStatus.UNKNOWN, machine.current().runtime.status)
    }

    @Test
    fun `restore is unknown and keeps prior verification metadata`() {
        machine.onPageStart("https://colab.research.google.com/")
        machine.onPageStop(true)
        val verifiedAt = machine.current().lastVerifiedAt
        clock.advance(Duration.ofMinutes(10))

        machine.onProcessRestored("https://colab.research.google.com/drive/abc", verifiedAt)
        val snapshot = machine.current()
        assertEquals(SessionStatus.UNKNOWN, snapshot.browser.status)
        assertEquals(StatusSource.RESTORE, snapshot.browser.source)
        assertEquals(verifiedAt, snapshot.lastVerifiedAt)
        assertEquals(SessionStatus.UNKNOWN, snapshot.job.status)
    }

    @Test
    fun `freshness becomes stale after five minutes`() {
        machine.onPageStart("https://colab.research.google.com/")
        machine.onPageStop(true)
        clock.advance(Duration.ofMinutes(4))
        assertFalse(machine.freshness().isStale)

        clock.advance(Duration.ofMinutes(2))
        assertTrue(machine.freshness().isStale)
    }

    @Test
    fun `navigation cannot claim job or runtime status`() {
        machine.observeJob(
            status = SessionStatus.RUNNING,
            source = StatusSource.NAVIGATION,
        )
        machine.observeRuntime(
            status = SessionStatus.CONNECTED,
            source = StatusSource.NETWORK,
        )
        assertEquals(SessionStatus.UNKNOWN, machine.current().job.status)
        assertEquals(SessionStatus.UNKNOWN, machine.current().runtime.status)
    }

    @Test
    fun `cooperative checkpoint can report job status`() {
        machine.observeJob(
            status = SessionStatus.RUNNING,
            source = StatusSource.COOPERATIVE_CHECKPOINT,
            detail = "Notebook checkpoint reported at 10:01Z.",
        )
        assertEquals(SessionStatus.RUNNING, machine.current().job.status)
    }

    @Test fun blankPageNeverVerifiesConnection() {
        machine.onPageStart("about:blank")
        machine.onPageStop(true)
        assertEquals(SessionStatus.UNKNOWN, machine.current().browser.status)
        assertEquals(null, machine.current().lastVerifiedAt)
    }
}
