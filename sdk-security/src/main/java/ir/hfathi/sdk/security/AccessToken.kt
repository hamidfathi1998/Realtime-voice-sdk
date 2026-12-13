package ir.hfathi.sdk.security

/** In-memory bearer credential. Expiry is Unix epoch milliseconds, never monotonic time. */
class AccessToken(private val secret: String, val expiresAtEpochMs: Long) {
    init {
        require(TOKEN_PATTERN.matches(secret)) { "Invalid bearer credential shape" }
        require(expiresAtEpochMs > 0) { "Token expiry must be positive epoch milliseconds" }
    }

    /** Sensitive: supply only to an authorized transport; never log this return value. */
    fun authorizationHeader(): String = "Bearer $secret"

    internal fun sameSecretAs(other: AccessToken): Boolean = secret == other.secret

    override fun toString(): String = "AccessToken(${Redaction.REDACTED}, expiresAtEpochMs=$expiresAtEpochMs)"

    private companion object {
        val TOKEN_PATTERN = Regex("[A-Za-z0-9._~+/=-]{1,8192}")
    }
}

/** The host supplies its own short-lived credential service. No persistence or vendor endpoint. */
interface TokenProvider {
    suspend fun getToken(): AccessToken
    suspend fun refreshToken(previous: AccessToken): AccessToken
}

class TokenException(cause: Throwable? = null) : Exception("Access token could not be obtained", cause)
