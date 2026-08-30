package com.mx.gingergram.mtproto;

import com.mx.gingergram.tl.TlWriter;
import com.mx.gingergram.tl.TlReader;
import java.io.IOException;
import java.security.MessageDigest;

/** Authenticated MTProto message envelope and monotonic session counters. */
public final class MtProtoSession {
    private final byte[] authKey;
    private final byte[] authKeyId;
    private final int dcId;
    private byte[] serverSalt;
    private final byte[] sessionId;
    private long lastMessageId;
    private long clockOffsetMillis;
    private int contentSequence;

    public MtProtoSession(Session session) {
        authKey = session.authKey; authKeyId = session.authKeyId; dcId = session.dcId;
        serverSalt = session.serverSalt; sessionId = session.sessionId;
        clockOffsetMillis = session.clockOffsetMillis;
        long correctedNow = System.currentTimeMillis() + clockOffsetMillis;
        if (correctedNow < 0 || MtProtoAuth.messageId(correctedNow) <= 0) clockOffsetMillis = 0;
        if (authKey.length != 256 || authKeyId.length != 8 || serverSalt.length != 8 || sessionId.length != 8) throw new IllegalArgumentException("session");
    }

    public synchronized byte[] encrypt(TlRequest request, boolean contentRelated) {
        return encryptOutgoing(request, contentRelated).packet;
    }

    public synchronized Outgoing encryptOutgoing(TlRequest request, boolean contentRelated) {
        byte[] body = request.encode();
        long messageId = nextMessageId();
        int seqNo = contentRelated ? (contentSequence++ * 2 + 1) : contentSequence * 2;
        byte[] plaintext = new TlWriter(32 + body.length).putRaw(serverSalt).putRaw(sessionId)
                .putLong(messageId).putInt(seqNo).putInt(body.length).putRaw(body).bytes();
        return new Outgoing(messageId, MtProtoCrypto.encrypt(authKey, plaintext, longFromLittleEndian(authKeyId)));
    }

    public synchronized Incoming decrypt(byte[] envelope) throws IOException {
        if (envelope.length < 40) throw new IOException("MTProto envelope too short");
        byte[] keyId = new byte[8]; byte[] messageKey = new byte[16]; byte[] ciphertext = new byte[envelope.length - 24];
        System.arraycopy(envelope, 0, keyId, 0, 8); System.arraycopy(envelope, 8, messageKey, 0, 16); System.arraycopy(envelope, 24, ciphertext, 0, ciphertext.length);
        byte[] plaintext = MtProtoCrypto.decrypt(authKey, messageKey, ciphertext, longFromLittleEndian(keyId));
        TlReader reader = new TlReader(plaintext);
        reader.getRaw(8);
        if (!MessageDigest.isEqual(sessionId, reader.getRaw(8)))
            throw new IOException("MTProto session mismatch");
        long messageId = reader.getLong(); int sequence = reader.getInt(); int length = reader.getInt();
        if (length < 0 || length > reader.remaining()) throw new IOException("Invalid MTProto body length");
        int padding = reader.remaining() - length;
        if (padding < 12 || padding > 1024) throw new IOException("Invalid MTProto padding");
        return new Incoming(messageId, sequence, reader.getRaw(length));
    }

    public synchronized void updateServerSalt(byte[] salt) {
        if (salt == null || salt.length != 8) throw new IllegalArgumentException("server_salt");
        serverSalt = salt;
    }

    public synchronized void setClockOffsetMillis(long offsetMillis) { clockOffsetMillis = offsetMillis; }

    public synchronized Session snapshot(UpdateState state) {
        return new Session(authKey, authKeyId, dcId, serverSalt, sessionId, System.currentTimeMillis(), state.pts, state.qts, state.date, state.seq, clockOffsetMillis);
    }

    public static final class Incoming {
        public final long messageId;
        public final int sequence;
        public final byte[] body;
        private Incoming(long messageId, int sequence, byte[] body) { this.messageId = messageId; this.sequence = sequence; this.body = body; }
    }

    public static final class Outgoing {
        public final long messageId;
        public final byte[] packet;
        private Outgoing(long messageId, byte[] packet) { this.messageId = messageId; this.packet = packet; }
    }

    private long nextMessageId() {
        long candidate = MtProtoAuth.messageId(System.currentTimeMillis() + clockOffsetMillis);
        if (candidate <= lastMessageId) candidate = lastMessageId + 4;
        return lastMessageId = candidate;
    }

    private static long longFromLittleEndian(byte[] bytes) {
        long value = 0;
        for (int i = 7; i >= 0; i--) value = (value << 8) | (bytes[i] & 255L);
        return value;
    }
}
