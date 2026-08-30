package com.mx.gingergram.mtproto;

import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import com.mx.gingergram.storage.SQLiteSessionStore;

/** Asynchronous MTProto transport owner; no public method performs network I/O. */
public final class MtProtoClient {
    private static final String TAG = "TGGB";
    private static final int MAX_PENDING = 64;
    private final HandlerThread worker = new HandlerThread("tggb-mtproto");
    private final Handler handler;
    private final Handler callbackHandler;
    private final SQLiteSessionStore sessionStore;
    private Socket socket;
    private OutputStream output;
    private volatile boolean stopped;
    private boolean transportStarted;
    private volatile int connectionGeneration;
    private volatile long clockOffsetMillis;
    private MtProtoSession session;
    private MtProtoHandshakeEngine handshake;
    private Callback<MtProtoHandshakeEngine.Result> handshakeCallback;
    private long handshakeMessageId;
    private String lastHost;
    private int lastPort;
    private final HashMap<Long, Pending> pending = new HashMap<Long, Pending>();
    private final UpdateState updateState = new UpdateState();
    private volatile boolean differenceRetry;
    private volatile Listener listener;
    private volatile int failedGeneration = -1;

    public interface Listener {
        void onUpdate(byte[] body);
        void onConnectionError(Throwable error);
    }

    public MtProtoClient(Handler callbackHandler, SQLiteSessionStore sessionStore) {
        this.sessionStore = sessionStore;
        worker.start();
        handler = new Handler(worker.getLooper());
        this.callbackHandler = callbackHandler != null ? callbackHandler : handler;
        Log.d(TAG, "client created store=" + (sessionStore != null));
    }

    public void setListener(Listener value) { listener = value; }

    public void connect(final String host, final int port, final Callback<Void> callback) {
        Log.d(TAG, "connect queued host=" + host + " port=" + port);
        handler.post(new Runnable() { public void run() {
            try {
                lastHost = host; lastPort = port; stopped = false;
                try { if (socket != null) socket.close(); } catch (Exception ignored) { }
                socket = new Socket(host, port);
                output = socket.getOutputStream();
                transportStarted = false;
                startReader(socket.getInputStream(), ++connectionGeneration);
                Log.d(TAG, "socket connected generation=" + connectionGeneration);
                callback(callback, null, null);
            } catch (Throwable e) { Log.e(TAG, "connect failed", e); callback(callback, null, e); }
        }});
    }

    public void connectHandshake(final String host, final int port, final MtProtoHandshakeEngine engine,
                                 final Callback<MtProtoHandshakeEngine.Result> callback) {
        Log.d(TAG, "handshake connect queued host=" + host + " port=" + port);
        handler.post(new Runnable() { public void run() {
            try {
                handshake = engine; handshakeCallback = callback; handshakeMessageId = messageId(); lastHost = host; lastPort = port; stopped = false;
                try { if (socket != null) socket.close(); } catch (Exception ignored) { }
                socket = new Socket(host, port); output = socket.getOutputStream(); transportStarted = false;
                startReader(socket.getInputStream(), ++connectionGeneration);
                Log.d(TAG, "handshake socket connected generation=" + connectionGeneration);
                writePayload(handshake.start(handshakeMessageId));
            } catch (final Throwable e) { Log.e(TAG, "handshake connect failed", e); if (callback != null) callbackHandler.post(new Runnable() { public void run() { callback.onError(e); }}); }
        }});
    }

    public void loadSession(final Callback<Session> callback) {
        if (sessionStore == null) { callback(callback, null, new IllegalStateException("No session store")); return; }
        try {
            sessionStore.load(new Callback<Session>() {
                public void onSuccess(final Session value) { handler.post(new Runnable() { public void run() {
                    Log.d(TAG, "client load session found=" + (value != null));
                    if (value != null) {
                        clockOffsetMillis = value.clockOffsetMillis; session = new MtProtoSession(value);
                        updateState.set(value.pts, value.qts, value.date, value.seq); renewSessionId();
                    }
                    callback(callback, value, null);
                }}); }
                public void onError(final Throwable error) { callback(callback, null, error); }
            });
        } catch (Throwable error) { callback(callback, null, error); }
    }

    public void reconnect(final Callback<Void> callback) {
        handler.post(new Runnable() { public void run() {
            if (lastHost == null) { callback(callback, null, new IllegalStateException("No previous connection")); return; }
            if (session == null && sessionStore != null) {
                try {
                    sessionStore.load(new Callback<Session>() {
                        public void onSuccess(final Session value) { handler.post(new Runnable() { public void run() {
                            if (value != null) { clockOffsetMillis = value.clockOffsetMillis; session = new MtProtoSession(value); updateState.set(value.pts, value.qts, value.date, value.seq); }
                            reconnectSocket(callback);
                        }}); }
                        public void onError(final Throwable error) { handler.post(new Runnable() { public void run() { callback(callback, null, error); }}); }
                    });
                } catch (final Throwable error) { callback(callback, null, error); }
                return;
            }
            reconnectSocket(callback);
        }});
    }

    private void reconnectSocket(Callback<Void> callback) {
        try { if (socket != null) socket.close(); } catch (Exception ignored) { }
        try {
            renewSessionId();
            socket = new Socket(lastHost, lastPort); output = socket.getOutputStream(); transportStarted = false;
            startReader(socket.getInputStream(), ++connectionGeneration); callback(callback, null, null);
        } catch (Throwable e) { callback(callback, null, e); }
    }

    public void reconnectWithBackoff(final int maxAttempts, final Callback<Void> callback) {
        if (maxAttempts < 1) { callback(callback, null, new IllegalArgumentException("maxAttempts")); return; }
        handler.post(new Runnable() { public void run() { reconnectAttempt(0, maxAttempts, callback); }});
    }

    private void reconnectAttempt(final int attempt, final int maxAttempts, final Callback<Void> callback) {
        try { if (socket != null) socket.close(); } catch (Exception ignored) { }
        try {
            if (lastHost == null) throw new IllegalStateException("No previous connection");
            renewSessionId();
            socket = new Socket(lastHost, lastPort); output = socket.getOutputStream(); transportStarted = false;
            startReader(socket.getInputStream(), ++connectionGeneration); callback(callback, null, null);
        } catch (final Throwable error) {
            if (attempt + 1 >= maxAttempts) { callback(callback, null, error); return; }
            long delay = Math.min(30000L, 1000L << Math.min(attempt, 5));
            handler.postDelayed(new Runnable() { public void run() { reconnectAttempt(attempt + 1, maxAttempts, callback); }}, delay);
        }
    }

    public void send(final TlRequest request, final Callback<byte[]> callback) {
        handler.post(new Runnable() { public void run() {
            try {
                if (output == null) throw new IllegalStateException("Not connected");
                if (session == null) throw new IllegalStateException("No authenticated MTProto session");
                MtProtoSession.Outgoing outgoing = session.encryptOutgoing(request, true);
                Log.d(TAG, "RPC send bodyBytes=" + request.encode().length + " msgId=" + outgoing.messageId);
                if (callback != null) synchronized (pending) {
                    if (pending.size() >= MAX_PENDING) throw new IllegalStateException("Too many pending RPCs");
                    pending.put(outgoing.messageId, new Pending(request, callback));
                }
                try { writePayload(outgoing.packet); }
                catch (Throwable writeError) {
                    synchronized (pending) { pending.remove(outgoing.messageId); }
                    throw writeError;
                }
                if (callback != null) {
                    final long requestId = outgoing.messageId;
                    scheduleTimeout(requestId);
                }
            } catch (Throwable e) { callback(callback, null, e); }
        }});
    }

    public void sendInitConnection(int layer, int apiId, String deviceModel,
                                   String systemVersion, String appVersion, TlRequest query,
                                   Callback<byte[]> callback) {
        String language = Locale.getDefault().getLanguage();
        send(MtProtoRequests.initConnection(layer, apiId, deviceModel, systemVersion,
                appVersion, language, language, query), callback);
    }

    public void stop() {
        Log.d(TAG, "client stop");
        stopped = true;
        handler.post(new Runnable() { public void run() {
            try { if (socket != null) socket.close(); } catch (Exception ignored) { }
            failPending(new IllegalStateException("MTProto client stopped"));
            if (sessionStore != null) sessionStore.close();
            worker.quit();
        }});
    }

    private void startReader(final InputStream input, final int generation) {
        // ponytail: dedicated blocking reader keeps command HandlerThread responsive; replace with Selector if thread count matters.
        new Thread(new Runnable() { public void run() {
            MtProtoFrameReader reader = new MtProtoFrameReader(new MtProtoFrameReader.Listener() {
                public void onFrame(final byte[] payload) {
                    try {
                        if (generation != connectionGeneration || stopped) return;
                        if (payload.length == 4) {
                            int transportError = (payload[0] & 255) | ((payload[1] & 255) << 8)
                                    | ((payload[2] & 255) << 16) | (payload[3] << 24);
                            if (transportError < 0) { Log.e(TAG, "transport error=" + transportError + " handshake=" + (handshake != null) + " session=" + (session != null)); throw new java.io.IOException("MTProto transport error " + transportError); }
                        }
                        Log.d(TAG, "RX frame bytes=" + payload.length + " handshake=" + (handshake != null) + " session=" + (session != null));
                        if (handshake != null && session == null) {
                            byte[] next = handshake.accept(MtProtoPlain.body(payload), messageId());
                            if (next != null) writePayload(next); else {
                                final MtProtoHandshakeEngine.Result result = handshake.result();
                                handshake = null;
                                clockOffsetMillis = result.serverTimeOffsetMillis;
                                Session ready = new Session(result.authKey, result.authKeyId, result.dcId, result.serverSalt, result.sessionId,
                                        System.currentTimeMillis(), 0, 0, 0, 0, clockOffsetMillis);
                                session = new MtProtoSession(ready);
                                finishHandshake(result, ready);
                            }
                            return;
                        }
                        MtProtoSession.Incoming incoming = session == null ? null : session.decrypt(payload);
                        if (incoming != null && (incoming.sequence & 1) != 0 && !isAck(incoming.body))
                            writePayload(session.encrypt(MtProtoRequests.msgsAck(incoming.messageId), false));
                        byte[] decodedBody = incoming == null ? payload : incoming.body;
                        java.util.ArrayList<MtProtoInbound.Message> bodies = MtProtoInbound.unwrap(decodedBody);
                        for (MtProtoInbound.Message bodyPart : bodies) dispatchBody(bodyPart.body, bodyPart.messageId == 0 && incoming != null ? incoming.messageId : bodyPart.messageId);
                    } catch (final Throwable error) {
                        Log.e(TAG, "reader frame failed", error);
                        if (generation != connectionGeneration || stopped) return;
                        failHandshake(error);
                        failPending(error);
                        connectionFailed(error, generation);
                        try { if (socket != null) socket.close(); } catch (Exception ignored) { }
                    }
                }
            });
            byte[] buffer = new byte[4096];
            try {
                int count;
                while (!stopped && (count = input.read(buffer)) != -1) reader.feed(buffer, 0, count);
            } catch (Throwable error) { if (generation == connectionGeneration) { failHandshake(error); failPending(error); connectionFailed(error, generation); } }
            if (generation == connectionGeneration && !stopped) {
                Throwable error = new IllegalStateException("MTProto connection closed");
                failPending(error); connectionFailed(error, generation);
            }
        }}, "tggb-mtproto-reader").start();
    }

    private void dispatchBody(byte[] body, long fallbackId) {
        try {
            if (session != null && body.length >= 12) {
                com.mx.gingergram.tl.TlReader control = new com.mx.gingergram.tl.TlReader(body);
                int controlId = control.getInt();
                if (controlId == 0xedab447b) {
                    long badMessageId = control.getLong(); control.getInt(); control.getInt();
                    retryAfterSalt(badMessageId, control.getRaw(8)); persistSession(); return;
                }
                if (controlId == 0x9ec20908) { control.getLong(); control.getLong(); session.updateServerSalt(control.getRaw(8)); persistSession(); return; }
                if (controlId == 0xa7eff811) {
                    long badId = control.getLong(); int badSeq = control.getInt(); int code = control.getInt();
                    if ((code == 16 || code == 17) && fallbackId != 0) retryAfterTime(badId, fallbackId);
                    else failBadMessage(badId, badSeq, code);
                    return;
                }
                if (controlId == 0xe317af7e) { requestUpdateState(); return; }
            }
            try { updateShortState(body); } catch (Exception ignored) { }
            try { applyDifferenceState(body); } catch (Exception ignored) { }
            persistSession();
            RpcResult.Parsed parsed = RpcResult.parse(body);
            long requestId = parsed.requestId == 0 ? fallbackId : parsed.requestId;
            final Pending request;
            synchronized (pending) { request = pending.remove(requestId); }
            final byte[] result = parsed.result == null ? body : parsed.result;
            if (parsed.error == null) applyDifferenceState(result);
            final Throwable error = parsed.error;
            if (request != null) callbackHandler.post(new Runnable() { public void run() { if (error == null) request.callback.onSuccess(result); else request.callback.onError(error); }});
            else if (error == null) updateReceived(body);
        } catch (Exception ignored) { }
    }

    private void updateReceived(final byte[] body) {
        final Listener current = listener;
        if (current != null) callbackHandler.post(new Runnable() { public void run() { current.onUpdate(body); }});
    }

    private void connectionFailed(final Throwable error, int generation) {
        if (stopped || generation != connectionGeneration || failedGeneration == generation) return;
        failedGeneration = generation;
        final Listener current = listener;
        if (current != null) callbackHandler.post(new Runnable() { public void run() { current.onConnectionError(error); }});
    }

    private void updateShortState(byte[] body) throws java.io.IOException {
        com.mx.gingergram.tl.TlReader reader = new com.mx.gingergram.tl.TlReader(body);
        int id = reader.getInt();
        if (id == 0x78d4dec1) {
            int nestedStart = reader.position();
            int nestedLength = reader.remaining() - 4;
            if (nestedLength > 0) updateShortState(slice(body, nestedStart, nestedLength));
            return;
        }
        if (id == 0x9015e101) {
            int flags = reader.getInt(); reader.getInt();
            int pts = reader.getInt(); int count = reader.getInt(); int date = reader.getInt();
            if ((flags & ((1 << 7) | (1 << 9) | (1 << 25))) != 0)
                throw new java.io.IOException("message fields unsupported in compact parser");
            updateState.advancePts(pts, count, date);
            return;
        }
        if (id != 0x313bc7f8 && id != 0x4d6deea5) return;
        int flags = reader.getInt(); reader.getInt();
        if (id == 0x313bc7f8) reader.getLong();
        else { reader.getLong(); reader.getLong(); }
        reader.getString(); int pts = reader.getInt(); int count = reader.getInt(); int date = reader.getInt();
        if ((flags & ((1 << 2) | (1 << 3) | (1 << 7) | (1 << 11) | (1 << 25))) != 0)
            throw new java.io.IOException("message fields unsupported in compact parser");
        updateState.advancePts(pts, count, date);
    }

    private void applyDifferenceState(byte[] body) throws java.io.IOException {
        com.mx.gingergram.tl.TlReader reader = new com.mx.gingergram.tl.TlReader(body);
        int id = reader.getInt();
        if (id == 0xa56c2a3e) updateState.set(reader.getInt(), reader.getInt(), reader.getInt(), reader.getInt());
        else if (id == 0x5d75a138) { updateState.date = reader.getInt(); updateState.seq = reader.getInt(); }
        else if (id == 0x4afe8f6d) updateState.pts = reader.getInt();
    }

    private static byte[] slice(byte[] value, int offset, int length) {
        byte[] result = new byte[length]; System.arraycopy(value, offset, result, 0, length); return result;
    }

    private void failPending(Throwable error) {
        HashMap<Long, Pending> copy;
        synchronized (pending) { copy = new HashMap<Long, Pending>(pending); pending.clear(); }
        for (Pending request : copy.values()) callback(request.callback, null, error);
    }

    private void failHandshake(final Throwable error) {
        final Callback<MtProtoHandshakeEngine.Result> callback = handshakeCallback;
        if (callback == null) return;
        handshakeCallback = null; handshake = null;
        Log.e(TAG, "handshake failed", error);
        callbackHandler.post(new Runnable() { public void run() { callback.onError(error); }});
    }

    private void finishHandshake(final MtProtoHandshakeEngine.Result result, Session ready) {
        Log.d(TAG, "handshake ready dc=" + result.dcId);
        final Callback<MtProtoHandshakeEngine.Result> callback = handshakeCallback;
        handshakeCallback = null;
        if (callback == null) return;
        if (sessionStore == null) { callbackHandler.post(new Runnable() { public void run() { callback.onSuccess(result); }}); return; }
        try {
            sessionStore.save(ready, new Callback<Void>() {
                public void onSuccess(Void ignored) { callbackHandler.post(new Runnable() { public void run() { callback.onSuccess(result); }}); }
                public void onError(final Throwable error) { callbackHandler.post(new Runnable() { public void run() { callback.onError(error); }}); }
            });
        } catch (final Throwable error) {
            callbackHandler.post(new Runnable() { public void run() { callback.onError(error); }});
        }
    }

    private void persistSession() {
        if (sessionStore == null || session == null) return;
        sessionStore.save(session.snapshot(updateState), null);
    }

    private void renewSessionId() {
        if (session == null) return;
        Session old = session.snapshot(updateState);
        session = new MtProtoSession(new Session(old.authKey, old.authKeyId, old.dcId, old.serverSalt,
                MtProtoAuth.randomNonce(8), old.createdAt, old.pts, old.qts, old.date, old.seq, clockOffsetMillis));
        persistSession();
    }

    private void retryAfterSalt(long badMessageId, byte[] salt) throws java.io.IOException {
        if (session == null) return;
        session.updateServerSalt(salt);
        Pending request;
        synchronized (pending) { request = pending.remove(badMessageId); }
        if (request == null) return;
        MtProtoSession.Outgoing outgoing = session.encryptOutgoing(request.request, true);
        synchronized (pending) { pending.put(outgoing.messageId, request); }
        writePayload(outgoing.packet);
        scheduleTimeout(outgoing.messageId);
    }

    private void failBadMessage(long messageId, int sequence, int code) {
        Pending request;
        synchronized (pending) { request = pending.remove(messageId); }
        if (request != null) callback(request.callback, null, new IllegalStateException("MTProto bad message " + code + "/" + sequence));
    }

    private void retryAfterTime(long badMessageId, long serverMessageId) throws java.io.IOException {
        clockOffsetMillis = MtProtoAuth.messageTimeMillis(serverMessageId) - System.currentTimeMillis();
        session.setClockOffsetMillis(clockOffsetMillis);
        Log.d(TAG, "clock synchronized after bad message");
        Pending request;
        synchronized (pending) { request = pending.remove(badMessageId); }
        if (request == null) return;
        MtProtoSession.Outgoing outgoing = session.encryptOutgoing(request.request, true);
        synchronized (pending) { pending.put(outgoing.messageId, request); }
        persistSession(); writePayload(outgoing.packet); scheduleTimeout(outgoing.messageId);
    }

    private void requestUpdateState() throws java.io.IOException {
        TlRequest request = MtProtoRequests.updatesGetDifference(updateState);
        MtProtoSession.Outgoing outgoing = session.encryptOutgoing(request, true);
        synchronized (pending) { pending.put(outgoing.messageId, new Pending(request, new Callback<byte[]>() {
            public void onSuccess(byte[] body) {
                try {
                    updateReceived(body);
                    boolean tooLong = body.length >= 4 && new com.mx.gingergram.tl.TlReader(body).getInt() == 0x4afe8f6d;
                    applyDifferenceState(body);
                    persistSession();
                    if (tooLong && !differenceRetry) {
                        differenceRetry = true;
                        handler.post(new Runnable() { public void run() {
                            try { requestUpdateState(); } catch (Exception ignored) { }
                        }});
                    } else differenceRetry = false;
                } catch (Exception ignored) { }
            }
            public void onError(Throwable ignored) { }
        })); }
        writePayload(outgoing.packet);
    }

    private static final class Pending {
        final TlRequest request;
        final Callback<byte[]> callback;
        Pending(TlRequest request, Callback<byte[]> callback) { this.request = request; this.callback = callback; }
    }

    private void scheduleTimeout(final long requestId) {
        handler.postDelayed(new Runnable() { public void run() {
            Pending expired;
            synchronized (pending) { expired = pending.remove(requestId); }
            if (expired != null) callback(expired.callback, null, new TimeoutException("MTProto RPC timeout"));
        }}, 30000);
    }

    private static boolean isAck(byte[] body) {
        if (body == null || body.length < 4) return false;
        try { return new com.mx.gingergram.tl.TlReader(body).getInt() == 0x62d6b459; }
        catch (java.io.IOException ignored) { return false; }
    }

    private synchronized void writePayload(byte[] payload) throws java.io.IOException {
        Log.d(TAG, "TX payload bytes=" + payload.length + " firstOnConnection=" + !transportStarted);
        output.write(MtProtoTransport.frame(payload, !transportStarted));
        output.flush(); transportStarted = true;
    }

    private synchronized long messageId() {
        long candidate = MtProtoAuth.messageId(System.currentTimeMillis() + clockOffsetMillis);
        if (candidate <= handshakeMessageId) candidate = handshakeMessageId + 4;
        return handshakeMessageId = candidate;
    }

    private <T> void callback(final Callback<T> callback, final T value, final Throwable error) {
        if (callback == null) return;
        callbackHandler.post(new Runnable() { public void run() { if (error == null) callback.onSuccess(value); else callback.onError(error); }});
    }
}
