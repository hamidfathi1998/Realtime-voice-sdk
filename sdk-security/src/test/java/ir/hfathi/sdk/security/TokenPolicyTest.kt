package ir.hfathi.sdk.security

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TokenPolicyTest {
    private class Provider : TokenProvider {
        val initial = AccessToken("Synthetic.initial", 200)
        val fresh = AccessToken("Synthetic.refreshed", 400)
        var gets = 0
        var refreshes = 0
        var get: suspend () -> AccessToken = { initial }
        var refresh: suspend (AccessToken) -> AccessToken = { fresh }
        override suspend fun getToken(): AccessToken { gets++; return get() }
        override suspend fun refreshToken(previous: AccessToken): AccessToken { refreshes++; return refresh(previous) }
    }

    @Test fun `valid tokens are reused in memory without calling refresh`() = runTest {
        val p = Provider()
        val policy = TokenPolicy(p) { 100 }
        assertSame(p.initial, policy.validToken())
        assertSame(p.initial, policy.validToken())
        assertEquals(1, p.gets)
        assertEquals(0, p.refreshes)
    }

    @Test fun `expiry boundary refreshes once and caches the returned token`() = runTest {
        val p = Provider()
        val policy = TokenPolicy(p) { 200 }
        p.refresh = { assertSame(p.initial, it); p.fresh }
        assertSame(p.fresh, policy.validToken())
        assertSame(p.fresh, policy.validToken())
        assertEquals(1, p.refreshes)
    }

    @Test fun `expired refresh result fails and leaves the policy retryable`() = runTest {
        val p = Provider()
        p.refresh = { AccessToken("Synthetic.expired", 200) }
        val policy = TokenPolicy(p) { 200 }
        assertTrue(runCatching { policy.validToken() }.exceptionOrNull() is TokenException)
        assertEquals(1, p.refreshes)
        p.refresh = { p.fresh }
        assertSame(p.fresh, policy.validToken())
    }

    @Test fun `server rejection forces a different credential even before expiry`() = runTest {
        val p = Provider()
        val policy = TokenPolicy(p) { 100 }
        policy.validToken()
        policy.rejected()
        p.refresh = { AccessToken("Synthetic.initial", 500) }
        assertTrue(runCatching { policy.validToken() }.exceptionOrNull() is TokenException)
        p.refresh = { p.fresh }
        assertSame(p.fresh, policy.validToken())
        assertSame(p.fresh, policy.validToken())
        assertEquals(2, p.refreshes)
    }

    @Test fun `provider and refresh exceptions are sanitized with original causes retained`() = runTest {
        val p = Provider()
        val original = IllegalStateException("synthetic-secret-in-provider-error")
        p.get = { throw original }
        val policy = TokenPolicy(p) { 200 }
        val error = runCatching { policy.validToken() }.exceptionOrNull() as TokenException
        assertSame(original, error.cause)
        assertFalse(error.toString().contains("synthetic-secret"))
        p.get = { p.initial }
        val explicit = TokenException()
        p.refresh = { throw explicit }
        assertSame(explicit, runCatching { policy.validToken() }.exceptionOrNull())
    }

    @Test fun `cancellation during initial load or refresh releases the policy mutex`() = runTest {
        for (refresh in listOf(false, true)) {
            val p = Provider()
            if (refresh) p.refresh = { awaitCancellation() } else p.get = { awaitCancellation() }
            val policy = TokenPolicy(p) { 200 }
            val job = launch { policy.validToken() }
            runCurrent()
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)
            p.get = { p.initial }
            p.refresh = { p.fresh }
            assertSame(p.fresh, policy.validToken())
        }
    }

    @Test fun `simultaneous acquisitions share the completed credential and cancellation does not consume it`() = runTest {
        val p = Provider()
        val ready = CompletableDeferred<AccessToken>()
        p.get = { ready.await() }
        val policy = TokenPolicy(p) { 100 }
        val first = async { policy.validToken() }
        val cancelled = launch { policy.validToken() }
        val third = async { policy.validToken() }
        runCurrent()
        cancelled.cancel()
        ready.complete(p.initial)
        assertSame(p.initial, first.await())
        assertSame(p.initial, third.await())
        cancelled.join()
        assertEquals(1, p.gets)
        assertEquals(0, p.refreshes)
    }

    @Test fun `a rejection racing initial load remains pending for the next acquisition`() = runTest {
        val p = Provider()
        val ready = CompletableDeferred<AccessToken>()
        p.get = { ready.await() }
        val policy = TokenPolicy(p) { 100 }
        val first = async { policy.validToken() }
        runCurrent()
        policy.rejected()
        ready.complete(p.initial)
        assertSame(p.initial, first.await())
        assertSame(p.fresh, policy.validToken())
        assertEquals(1, p.refreshes)
    }

    @Test fun `tokens expiring while acquired fail instead of being returned as fresh`() = runTest {
        val p = Provider()
        val times = ArrayDeque(listOf(100L, 200L))
        val policy = TokenPolicy(p) { times.removeFirst() }
        assertTrue(runCatching { policy.validToken() }.exceptionOrNull() is TokenException)
        assertEquals(0, p.refreshes)
    }

    @Test fun `default epoch clock supports an explicit synthetic future token`() = runTest {
        val token = AccessToken("Synthetic.clock", System.currentTimeMillis() + 60_000)
        val p = Provider().also { it.get = { token } }
        assertSame(token, TokenPolicy(p).validToken())
        assertEquals("Operation cancelled", Redaction.error(CancellationException("secret")))
    }
}
