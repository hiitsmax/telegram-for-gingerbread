# MTProto implementation

This package implements the minimal MTProto 2.0 and Telegram API path required by TGGB. It is native Java for Android API 10, uses no runtime protocol dependency, and keeps all network and cryptographic work off the main thread.

## Protocol flow

```text
TCP socket
  → abridged transport framing
  → unauthenticated authorization-key handshake
  → encrypted MTProto session
  → TL requests, RPC results, and updates
```

1. `MtProtoClient.connectHandshake(...)` opens the socket and starts `MtProtoHandshakeEngine`.
2. The engine performs `req_pq_multi`, RSA_PAD, Diffie-Hellman, and `dh_gen`, using keys supplied by `RsaKeyResolver`.
3. The resulting `auth_key`, salt, session ID, DC ID, and clock offset are stored through `SQLiteSessionStore`.
4. `MtProtoSession` encrypts outgoing requests and authenticates, decrypts, and validates incoming envelopes.
5. `MtProtoClient` correlates `rpc_result` values by message ID, acknowledges content-related messages, dispatches updates, and maintains the update cursor.

`dcId` must match the selected TCP endpoint, including the `+10000` offset for test DCs. The RSA resolver must provide the modulus and exponent for a fingerprint returned by Telegram. User login and the `api_id`/`api_hash` credentials remain application-layer concerns.

## Package responsibilities

- `MtProtoClient` owns the worker, socket lifecycle, pending RPCs, timeouts, reconnects, and callbacks. A dedicated blocking reader thread feeds the worker so socket reads do not block commands.
- `MtProtoTransport` and `MtProtoFrameReader` implement incremental abridged framing.
- `MtProtoPlain`, `MtProtoHandshake`, `MtProtoHandshakeEngine`, and `MtProtoAuth` implement the unauthenticated authorization-key exchange.
- `MtProtoCrypto` implements MTProto 2.0 key derivation and AES-256-IGE.
- `Session`, `MtProtoSession`, and `UpdateState` hold authenticated session and cursor state. Persistent storage remains in `com.mx.gingergram.storage`.
- `MtProtoInbound` unwraps bounded `msg_container` and `gzip_packed` payloads.
- `MtProtoRequests` contains only the layer-specific requests used by the app: login, dialogs, history, sending, updates, avatars, and media-DC authorization.
- `DialogsParser`, `HistoryParser`, and `UpdatesParser` are bounded, layer-specific projections. They do not materialize the complete Telegram TL object graph.
- `TlRequest`, `Callback`, `RpcResult`, and `RsaKeyResolver` are the small public boundaries used by the client.
- TL primitive encoding and decoding live in `com.mx.gingergram.tl`.

## Minimal API

```java
import com.mx.gingergram.storage.SQLiteSessionStore;

SQLiteSessionStore store = new SQLiteSessionStore(context);
MtProtoClient client = new MtProtoClient(callbackHandler, store);
MtProtoHandshakeEngine handshake = new MtProtoHandshakeEngine(rsaKeys, dcId);
client.connectHandshake(host, port, handshake, callback);
```

After `onSuccess`, the authenticated session has been saved and the client can send encrypted `TlRequest` values. Use `client.sendInitConnection(...)` for the first authenticated RPC.

## Intentional boundaries

- The implementation targets Telegram layer 223 and only the constructors required by the current application flows.
- Inbound nesting is capped at 8 levels and gzip output at 4 MiB.
- The pending RPC queue is capped at 64 entries and each request has a 30-second timeout.
- The persisted `auth_key` must be exactly 256 bytes. Every reconnect creates a new `session_id`.
- Complex `updates.difference` payloads remain raw unless the current cursor flow needs them.
- Unknown or unsupported constructors fail explicitly instead of being guessed.
- Logs must never include phone numbers, OTPs, `api_hash`, nonces, `auth_key`, salts, access hashes, or raw payloads.

## Verification

The parser and request classes with a `main(...)` method contain small assertion-based self-checks. The minimum project check is:

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew :app:assembleDebug
```

A successful build proves API 10 compilation only. Handshake, authenticated RPC, emulator, and physical-device behavior are separate runtime evidence.

## Protocol references

- [Creating an Authorization Key](https://core.telegram.org/mtproto/auth_key)
- [MTProto 2.0 description](https://core.telegram.org/mtproto/description)
- [Abridged transport](https://core.telegram.org/mtproto/mtproto-transports#abridged)
- [TL language](https://core.telegram.org/mtproto/TL)
