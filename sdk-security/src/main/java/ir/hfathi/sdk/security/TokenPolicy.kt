package ir.hfathi.sdk.security

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** Refreshes an expired/rejected token at most once per acquisition; never retries a connection. */
class TokenPolicy(
    private val provider: TokenProvider,
    private val epochTimeMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val rejectionGeneration = AtomicLong()
    private var acceptedGeneration = 0L
    private var cached: AccessToken? = null

    fun rejected() {
        rejectionGeneration.incrementAndGet()
    }

    suspend fun validToken(): AccessToken = mutex.withLock {
        val generation = rejectionGeneration.get()
        try {
            val previous = cached ?: provider.getToken()
            val wasRejected = generation != acceptedGeneration
            val token = if (wasRejected || previous.expiresAtEpochMs <= epochTimeMs()) {
                val refreshed = provider.refreshToken(previous)
                if (wasRejected && refreshed.sameSecretAs(previous)) throw TokenException()
                refreshed
            } else previous
            if (token.expiresAtEpochMs <= epochTimeMs()) throw TokenException()
            acceptedGeneration = generation
            cached = token
            token
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: TokenException) {
            throw failure
        } catch (failure: Exception) {
            throw TokenException(failure)
        }
    }
}
