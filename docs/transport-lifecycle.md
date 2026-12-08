# WebSocket lifecycle and frame I/O (Chapter 3, tasks 6–7)

`OkHttpTransportManager` implements the connection lifecycle and binary frame I/O of
`TransportManager`. Heartbeat scheduling and automatic reconnection remain separate tasks.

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
- Terminal attempts release their private client, executor, connection pool, and
  listeners. Register listeners again before a subsequent connection.
- Failed attempts emit a sanitized `onError`, then one `onDisconnected`. HTTP 401/403
  map to authentication errors; interrupted I/O/timeouts map to timeout errors;
  other connection failures map to transport errors. HTTP authentication status
  takes precedence if present. An invalid config is returned directly without starting an attempt.
- Callbacks are serialized and reentrant; do not block a callback waiting for another
  thread to call the manager. Listener exceptions cannot prevent resource cleanup.
- Events from an older connection cannot close or reopen a newer connection.

## Frame I/O and listener dispatch

- `send` requires a completed handshake. Before connect, during the handshake, and
  after close it returns `IllegalStateException` without transmitting or notifying listeners.
- Each `ProtocolFrame.toBytes()` is sent as one binary WebSocket message. Success
  means local queue acceptance, not delivery or acknowledgment. A rejected send or
  thrown send exception returns failure, releases the connection, and emits a
  sanitized error followed by disconnect. No retry, frame queue, or scheduler is added.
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
