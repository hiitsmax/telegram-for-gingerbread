package com.mx.gingergram.mtproto;

import com.mx.gingergram.tl.TlWriter;

/** Plain MTProto envelope used only while creating auth_key. */
public final class MtProtoPlain {
    private static final int REQ_PQ_MULTI = 0xbe7e8ef1;

    private MtProtoPlain() { }

    public static byte[] reqPqMultiBody(long messageId, byte[] nonce) {
        if (nonce == null || nonce.length != 16) throw new IllegalArgumentException("nonce");
        TlWriter body = new TlWriter(20);
        body.putInt(REQ_PQ_MULTI).putInt128(nonce);
        return envelope(messageId, body.bytes());
    }

    public static byte[] envelope(long messageId, byte[] bodyBytes) {
        TlWriter packet = new TlWriter(24 + bodyBytes.length);
        packet.putLong(0L).putLong(messageId).putInt(bodyBytes.length).putRaw(bodyBytes);
        while ((packet.size() & 3) != 0) packet.putInt(0);
        return packet.bytes();
    }

    public static byte[] body(byte[] plaintextEnvelope) throws java.io.IOException {
        com.mx.gingergram.tl.TlReader reader = new com.mx.gingergram.tl.TlReader(plaintextEnvelope);
        if (reader.getLong() != 0L) throw new java.io.IOException("Plain MTProto auth_key_id");
        reader.getLong();
        int length = reader.getInt();
        if (length < 0 || length > reader.remaining()) throw new java.io.IOException("Plain MTProto length");
        return reader.getRaw(length);
    }
}
