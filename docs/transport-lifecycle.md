# WebSocket lifecycle, frame I/O and recovery (tasks 6–7, 27)

`OkHttpTransportManager` implements the connection lifecycle, binary frame I/O, SDK
heartbeat and bounded reconnection policy of `TransportManager`.

Both transport APIs (`ir.hfathi.sdk.transport`) and wire models
(`ir.hfathi.sdk.protocol`) belong to `:sdk-transport`, not separate artifacts.
See [ADR 0001](adr/0001-sdk-package-and-module-boundaries.md) for the canonical
package decision, compatibility limits and module boundaries. These notes describe
the implementation after prerequisite tasks 6–7, not proof that an exported patch
has been integrated or released.

- Register `TransportListener`s before calling `connect`.
- `connect(config).isSuccess` means the asynchronous handshake was accepted, not that
  the server accepted it. Use `onConnected` and `isConnected` for actual connection state.
- Only `ws://` and `wss://` are accepted. With `useSSL = true` (the default), `wss://`
  is mandatory. Plaintext is opt-in; disabling that requirement still permits TLS.
- Connection/read/write timeouts must be 1 through `Int.MAX_VALUE` milliseconds.
  Zero/infinite or overflowing timeouts are rejected before creating a client.
- A second `connect` while connecting or connected fails without creating a second socket.
- `disconnect` is idempotent. It immediately cancels the owned socket/client; it is
  not a graceful frame-queue drain. A remote close is acknowledged normally.
- Terminal attempts release their private client, executor and connection pool. During
  bounded reconnect, listeners remain registered; explicit `disconnect` clears them.
- Failed attempts emit a sanitized `onError`. Exhaustion emits one `onDisconnected`;
  recoverable failures keep listeners and schedule another attempt. HTTP 401/403
  map to authentication errors; interrupted I/O/timeouts map to timeout errors;
  other connection failures map to transport errors. HTTP authentication status
  takes precedence if present. An invalid config is returned directly without starting an attempt.
- Callbacks are serialized and reentrant; do not block a callback waiting for another
  thread to call the manager. Listener exceptions cannot prevent resource cleanup.
- Events from an older connection cannot close or reopen a newer connection.
- After an opened connection closes or fails, the manager keeps listeners registered and
  schedules at most `maxReconnectAttempts` new attempts using capped exponential backoff
  and injectable jitter. A successful open resets the retry counter. Reconnect does not
  resume an application session or replay frames.
- After open and each matching response, the manager waits `heartbeatIntervalMs`
  (default 30 seconds), then sends one binary `HEARTBEAT` `ProtocolFrame`. The payload
  is an opaque eight-byte probe ID. Only an incoming `HEARTBEAT` with the same payload
  clears the liveness timeout (default 10 seconds). Missing echo, send rejection or
  scheduler failure terminates the attempt and enters the same bounded reconnect policy.
  OkHttp RFC 6455 ping/pong is separate and does not satisfy this SDK heartbeat.
- Probe sequence numbers are independent of application PCM/control sequences. The
  reference server echoes probe payloads without consuming the application receive
  sequence or its configured disconnect budget; server responses keep a single
  outgoing stream. Timestamps use local monotonic nanoseconds; they are not a latency
  measurement or a clock shared with the server.
- Retry delay is `min(maxBackoff, initialBackoff * 2^(retry-1))`, jittered by the
  configured ratio and clamped to 1 ms through `maxBackoffMs`. Defaults are five
  retries, 1–32 second base delay and 20% jitter. The budget resets only after open.
  A throwing synchronous factory still returns accepted success if a retry remains
  owned. Send failures return their original failure while recovery remains asynchronous.
- `disconnect` allows a later explicit `connect` after listeners are registered again.
  `close` permanently disables connect and shuts down the scheduler. Captured cancelled
  callbacks and old sockets cannot affect a later attempt or session.
- The existing session client treats transport `onError` as terminal and stops its
  owned audio/transport. This task adds transport recovery; the sample still uses
  Stop/Start after session failure. It does not promise seamless microphone/session
  resumption, queued audio replay or token refresh during an automatic transport retry.

## Frame I/O and listener dispatch

- `send` requires a completed handshake. Before connect, during the handshake, and
  after close it returns `IllegalStateException` without transmitting or notifying listeners.
- Each `ProtocolFrame.toBytes()` is sent as one binary WebSocket message. Success
  means local queue acceptance, not delivery or acknowledgment. A rejected send or
  thrown send exception returns failure, releases the attempt, emits a sanitized error
  and enters bounded reconnect when retries remain. No frame queue or replay is added.
- Each binary message must contain exactly one `ProtocolFrame`. Malformed headers,
  lengths, checksums, and all text messages produce nonterminal `INVALID_FRAME`
  errors without exposing input contents. A later valid frame can still be received.
- Open, frame, and nonterminal-error dispatch use a registration-ordered snapshot:
  duplicates are ignored, removals skip pending callbacks, and newly added listeners
  start with the next event. Host exceptions are isolated. A reentrant disconnect
  stops the remaining live-event callbacks; old-attempt messages are ignored.
- Terminal notifications use the closing attempt's captured listener snapshot, which
  has already been cleared from the manager. Mutations cannot invalidate iteration.
  If a terminal callback starts a new attempt, remaining old terminal callbacks are
  suppressed, even if the new attempt also terminates synchronously. Register listeners
  again for that new attempt. No old frame/error callback can enter it.
- An `onConnected` callback may immediately call `send`, including with an injectable
  factory that reports open synchronously.

Verification uses deterministic injected connections plus local MockWebServer tests;
it does not require a public backend, credentials, emulator, or Android device.

## Reproduce task-27 verification

```sh
./gradlew :sdk-transport:testDebugUnitTest :sdk-transport:reconnectCoverage :sdk-transport:securityBoundaryCoverage :sdk-transport:compileDebugAndroidTestKotlin :sdk-transport:assembleDebug
./gradlew -p reference-server check installDist
sh reference-server/scripts/setup-local-tls.sh
python3 sdk-transport/scripts/check-reference-reconnect.py
```

Use the documented JDK 17 in `JAVA_HOME`. The live check starts its own loopback
Netty TLS server, trusts only the generated local CA, keeps hostname verification,
exchanges exact in-memory PCM, waits for matching SDK heartbeat echoes, triggers a
configured remote close and verifies a new connection and PCM exchange. It closes
the client and server afterward. It does not use a microphone or measure sound quality.
The deterministic tests use virtual time, including cancelled/late callbacks, timeout,
jitter bounds, retry exhaustion/recovery, callback mutation and scheduling failures.
Coverage includes complete changed manager/config/scheduler classes and all existing
OkHttp adapter classes, with a nonempty 100% line/branch gate.
