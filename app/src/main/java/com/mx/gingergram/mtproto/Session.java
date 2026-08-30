package com.mx.gingergram.mtproto;

public final class Session {
    public final byte[] authKey;
    public final byte[] authKeyId;
    public final int dcId;
    public final byte[] serverSalt;
    public final byte[] sessionId;
    public final long createdAt;
    public final long clockOffsetMillis;
    public final int pts, qts, date, seq;

    public Session(byte[] authKey, byte[] authKeyId, int dcId, byte[] serverSalt, byte[] sessionId, long createdAt, int pts, int qts, int date, int seq, long clockOffsetMillis) {
        if (authKey == null || authKey.length != 256 || authKeyId == null || authKeyId.length != 8
                || serverSalt == null || serverSalt.length != 8 || sessionId == null || sessionId.length != 8)
            throw new IllegalArgumentException("session data");
        this.authKey = copy(authKey); this.authKeyId = copy(authKeyId); this.dcId = dcId;
        this.serverSalt = copy(serverSalt); this.sessionId = copy(sessionId); this.createdAt = createdAt;
        this.pts = pts; this.qts = qts; this.date = date; this.seq = seq; this.clockOffsetMillis = clockOffsetMillis;
    }

    private static byte[] copy(byte[] value) {
        byte[] result = new byte[value.length];
        System.arraycopy(value, 0, result, 0, value.length);
        return result;
    }
}
