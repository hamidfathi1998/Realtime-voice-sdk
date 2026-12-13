package ir.hfathi.sdk.transport

import ir.hfathi.sdk.security.AccessToken
import ir.hfathi.sdk.security.Redaction

data class WebSocketConfig(
    val url: String,
    val useSSL: Boolean = true,
    val connectionTimeoutMs: Long = 10000,
    val readTimeoutMs: Long = 30000,
    val writeTimeoutMs: Long = 30000,
    val maxReconnectAttempts: Int = 5,
    val initialBackoffMs: Long = 1000,
    val maxBackoffMs: Long = 32000,
    val heartbeatIntervalMs: Long = 30000,
    val heartbeatTimeoutMs: Long = 10000,
    val reconnectJitterRatio: Double = 0.2,
    val accessToken: AccessToken? = null
) {
    // URLs can contain credentials, query tokens or user identifiers.
    override fun toString(): String = "WebSocketConfig(url=${Redaction.REDACTED}, useSSL=$useSSL, accessToken=$accessToken)"
}
