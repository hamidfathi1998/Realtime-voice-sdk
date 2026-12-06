# WebSocket connection lifecycle (Chapter 3, task 6)

`OkHttpTransportManager` implements the connection lifecycle of `TransportManager`.
It does not yet implement frame I/O, heartbeat, or automatic reconnection. `send`
returns an explicit `UnsupportedOperationException` failure until the frame-I/O task.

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

Verification uses deterministic injected connections plus local MockWebServer tests;
it does not require a public backend, credentials, emulator, or Android device.
