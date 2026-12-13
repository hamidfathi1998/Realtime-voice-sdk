package ir.hfathi.sdk.security

import kotlinx.coroutines.CancellationException
import java.util.Locale

/** Safe diagnostic projections; original values remain available to the owning operation. */
object Redaction {
    const val REDACTED = "[REDACTED]"

    private val privateHeaders = setOf("authorization", "proxy-authorization", "cookie", "set-cookie",
        "x-api-key", "api-key", "x-auth-token", "x-access-token")

    fun header(name: String, value: String): String =
        if (name.lowercase(Locale.ROOT) in privateHeaders) REDACTED else value

    @Suppress("UNUSED_PARAMETER")
    fun transcript(text: String): String = REDACTED

    fun error(failure: Throwable): String = when (failure) {
        is TokenException -> "Authentication failed"
        is CancellationException -> "Operation cancelled"
        else -> "SDK operation failed"
    }
}
