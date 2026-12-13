package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.security.AccessToken
import ir.hfathi.sdk.security.Redaction
import ir.hfathi.sdk.security.TokenProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTokenTest {
    private class Provider : TokenProvider {
        val initial = AccessToken("Synthetic.session-initial", 100)
        val refreshed = AccessToken("Synthetic.session-refreshed", 300)
        var refreshes = 0
        var get: suspend () -> AccessToken = { initial }
        var refresh: suspend (AccessToken) -> AccessToken = { refreshed }
        override suspend fun getToken() = get()
        override suspend fun refreshToken(previous: AccessToken): AccessToken { refreshes++; return refresh(previous) }
    }

    @Test fun `expired credential is refreshed before connection and never appears in config diagnostics`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val provider = Provider()
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
            tokenProvider = provider, tokenEpochTimeMs = { 100 })
        client.startSession()
        assertSame(provider.refreshed, f.transport.configs.single().accessToken)
        assertFalse(f.transport.configs.single().toString().contains("Synthetic"))
        assertEquals(1, provider.refreshes)
        client.stopSession()
    }

    @Test fun `a rejected token fails once then refreshes on the next explicit start`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val provider = Provider()
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
            tokenProvider = provider, tokenEpochTimeMs = { 50 })
        f.transport.open = { it.onError(ErrorFrame(ErrorCode.AUTHENTICATION_FAILED, "Synthetic.server-reason")) }
        assertTrue(runCatching { client.startSession() }.exceptionOrNull() is VoiceError.Authentication)
        assertEquals(1, f.transport.configs.size)
        assertEquals(0, provider.refreshes)
        assertTrue(client.state.value is SessionState.Failed)
        f.transport.open = { it.onConnected() }
        client.startSession()
        assertEquals(1, provider.refreshes)
        assertSame(provider.refreshed, f.transport.configs.last().accessToken)
        client.stopSession()
    }

    @Test fun `runtime auth rejection also invalidates the cached token for recovery`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val provider = Provider()
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
            tokenProvider = provider, tokenEpochTimeMs = { 50 })
        client.startSession()
        f.transport.listener!!.onError(ErrorFrame(ErrorCode.AUTHENTICATION_FAILED, "denied"))
        runCurrent()
        assertTrue(client.state.value is SessionState.Failed)
        client.startSession()
        assertSame(provider.refreshed, f.transport.configs.last().accessToken)
        assertEquals(1, provider.refreshes)
        client.stopSession()
    }

    @Test fun `provider failure or still rejected refresh never opens audio or transport`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val provider = Provider()
        val synthetic = IllegalStateException("Synthetic.secret-provider-error")
        provider.get = { throw synthetic }
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
            tokenProvider = provider, tokenEpochTimeMs = { 100 })
        val error = runCatching { client.startSession() }.exceptionOrNull() as VoiceError.Authentication
        assertFalse(error.message.contains("Synthetic"))
        assertEquals("SDK operation failed", Redaction.error(error))
        assertSame(synthetic, error.cause!!.cause)
        assertTrue(f.calls.trace.isEmpty())
        provider.get = { provider.initial }
        provider.refresh = { provider.initial }
        assertTrue(runCatching { client.startSession() }.exceptionOrNull() is VoiceError.Authentication)
        assertTrue(f.calls.trace.isEmpty())
        client.stopSession()
    }

    @Test fun `stop during token load or refresh cancels the provider and can restart`() = runTest {
        for (refresh in listOf(false, true)) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val f = SessionFixture(dispatcher)
            val provider = Provider()
            if (refresh) provider.refresh = { awaitCancellation() } else provider.get = { awaitCancellation() }
            val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
                tokenProvider = provider, tokenEpochTimeMs = { 100 })
            val start = launch { client.startSession() }
            runCurrent()
            assertEquals(SessionState.Connecting, client.state.value)
            client.stopSession()
            start.join()
            assertTrue(start.isCancelled)
            assertEquals(SessionState.Idle, client.state.value)
            assertTrue(f.calls.trace.isEmpty())
            provider.get = { provider.initial }
            provider.refresh = { provider.refreshed }
            client.startSession()
            client.stopSession()
        }
    }

    @Test fun `single attempt keeps the configured token and heartbeat settings without a provider`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val config = f.config.copy(accessToken = AccessToken("Synthetic.configured", 300),
            heartbeatIntervalMs = 5000, heartbeatTimeoutMs = 1000)
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, config, dispatcher)
        client.startSession()
        assertEquals(config.copy(maxReconnectAttempts = 0), f.transport.configs.single())
        client.stopSession()
    }

    @Test fun `delayed token load and refresh complete before the single connection attempt`() = runTest {
        for (refresh in listOf(false, true)) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val f = SessionFixture(dispatcher)
            val provider = Provider()
            val ready = CompletableDeferred<AccessToken>()
            if (refresh) provider.refresh = { ready.await() } else provider.get = { ready.await() }
            val config = f.config.copy(
                url = if (refresh) "wss://example.invalid/secure" else "ws://example.invalid/test",
                useSSL = refresh, connectionTimeoutMs = 321, readTimeoutMs = 654,
                writeTimeoutMs = 987, maxReconnectAttempts = 2,
                initialBackoffMs = 17, maxBackoffMs = 91
            )
            val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, config, dispatcher,
                tokenProvider = provider, tokenEpochTimeMs = { if (refresh) 100 else 50 })
            val start = launch { client.startSession() }
            runCurrent()
            assertEquals(SessionState.Connecting, client.state.value)
            assertTrue(f.calls.trace.isEmpty())
            ready.complete(provider.refreshed)
            start.join()
            assertEquals(SessionState.Listening, client.state.value)
            assertEquals(config.copy(accessToken = provider.refreshed, maxReconnectAttempts = 0),
                f.transport.configs.single())
            assertEquals(if (refresh) 1 else 0, provider.refreshes)
            client.stopSession()
            assertEquals(SessionState.Idle, client.state.value)
        }
    }

    @Test fun `default epoch clock accepts a synthetic future credential`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = SessionFixture(dispatcher)
        val provider = Provider()
        val future = AccessToken("Synthetic.session-clock", System.currentTimeMillis() + 60_000)
        provider.get = { future }
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, dispatcher,
            tokenProvider = provider)
        client.startSession()
        assertSame(future, f.transport.configs.single().accessToken)
        assertEquals(0, provider.refreshes)
        client.stopSession()
    }
}
