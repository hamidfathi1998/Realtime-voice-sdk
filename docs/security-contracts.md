# Token and diagnostic contracts

`:sdk-security` is Kotlin/JVM-only, with no Android/core/adapter dependencies. It
provides `AccessToken`, suspend `TokenProvider.getToken` / `refreshToken`, `TokenPolicy`
and `Redaction`. Transport exposes it because `WebSocketConfig.accessToken` is a
public optional value; the client exposes it for its injectable token provider.
Core remains independent of these modules. There is no credential service,
persistence, environment-secret lookup, sample secret, or public server integration.
See [SDK usage](sdk-usage.md#inject-application-credentials) for the host injection
point. The local reference server issues and validates no tokens.

`AccessToken` holds a bearer value in memory and an expiry in Unix epoch milliseconds.
It accepts 1..8,192 bearer ASCII characters and a positive expiry; it rejects CR/LF,
whitespace, Unicode and invalid header characters. The host/provider chooses the
credential's short lifetime and obtains it from its own trusted service. The SDK
does not assert the token's signature, audience, scope or server acceptance. Its
`toString` redacts the secret; `authorizationHeader()` intentionally returns sensitive
data solely for an authorized transport. JVM strings are not guaranteed zeroizable.

The optional `DefaultRealtimeVoiceClient(tokenProvider = ..., tokenEpochTimeMs = ...)`
obtains a valid token **before** registering/connecting transport or starting audio.
The default clock is wall-clock epoch milliseconds, not the PCM monotonic clock.
`TokenPolicy` serializes acquisition, caches only in memory, and refreshes an expired
or previously rejected token once per acquisition. The returned token must still be
unexpired at completion. Rejection forces a different bearer value; failure keeps
the policy retryable. A rejection racing acquisition stays pending for the next
acquisition. Provider exceptions become sanitized `TokenException` with original
causes retained; coroutine cancellation is propagated and releases ownership.

Authentication callback failure invalidates the cached token and fails the current
session. After cleanup, a **new explicit** start refreshes it; the composed session
does not reconnect transparently or perform a vendor authentication exchange.
Standalone transport retries reuse the configured token without provider refresh.
Cancellation/stop while obtaining/refreshing a
token opens no audio/socket resources. Without a provider, the configured optional
access token is forwarded unchanged, and the caller owns its expiry policy.

Transport adds `Authorization: Bearer ...` to the upgrade request only when a token
is supplied. TLS remains the default (`useSSL = true` rejects `ws://`). Only plaintext
loopback tests set `useSSL = false`; real WSS tests retain CA and hostname validation.
That opt-out does not change the default or disable certificate validation for WSS.
`WebSocketConfig.toString` redacts the entire URL and token,
since URLs can contain query credentials or user identifiers. No SDK logger emits
headers, transcripts or raw exceptions.

For host diagnostics, `Redaction.header` replaces Authorization, Proxy-Authorization,
Cookie, Set-Cookie, X-API-Key, API-Key, X-Auth-Token and X-Access-Token values, with
locale-independent case matching. Other header values pass through; callers must
classify any additional private headers themselves. `Redaction.transcript` always
returns `[REDACTED]`, including for empty text. `Redaction.error` emits only a generic
category and never the message/cause. Public transcript events still deliver their
intended text to the host; the diagnostic projection does not alter product data.
Programmatic errors retain original causes: use the safe projection for logs, not
raw stack traces. No regex-based guarantee about arbitrary unlabelled text is claimed.

Run as one command:

```bash
./gradlew :sdk-security:test :sdk-security:securityCoverage \
  :sdk-transport:testDebugUnitTest :sdk-transport:securityBoundaryCoverage \
  :sdk-client:testDebugUnitTest :sdk-client:sessionCoverage --console=plain
```

The security gate covers its entire production package including coroutine classes;
the transport gate covers every OkHttp implementation and `WebSocketConfig`, and the
client gate covers all client logic. Each requires nonempty 100% lines/branches,
without executable exclusions. Reports are under each module's `build/reports/`.
Tests use synthetic credentials, virtual time/fakes and a local MockWebServer upgrade;
they do not verify a real credential service, TLS peer or physical audio device.
